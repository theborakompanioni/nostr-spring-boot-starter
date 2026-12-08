package org.tbk.nostr.example.relay;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.template.NostrTemplate;
import org.tbk.nostr.util.MoreEvents;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ThreadPoolExecutor;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.instanceOf;
import static org.hamcrest.Matchers.is;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "sqlite-test"})
class NostrRelaySqliteTest {

    @Autowired
    private NostrRelayExampleApplicationProperties applicationProperties;

    @Autowired
    private NostrTemplate nostrTemplate;

    @Autowired
    private DataSource dataSource;

    @Test
    void itShouldUsePartialIndexesToFindPurgeableEvents() throws SQLException {
        try (java.sql.Connection connection = dataSource.getConnection();
             java.sql.Statement statement = connection.createStatement()) {
            for (String column : List.of("deleted_at", "expires_at")) {
                StringBuilder plan = new StringBuilder();
                // with bound parameters, like the queries issued by hibernate
                try (java.sql.PreparedStatement prepared = connection.prepareStatement(
                        "explain query plan select e.id from event e where e.%s < ? and e.purged_at is null and e.kind <> ? limit ?".formatted(column))) {
                    prepared.setLong(1, 1L);
                    prepared.setInt(2, 5);
                    prepared.setInt(3, 1000);
                    try (java.sql.ResultSet resultSet = prepared.executeQuery()) {
                        while (resultSet.next()) {
                            plan.append(resultSet.getString("detail")).append('\n');
                        }
                    }
                }
                assertThat(plan.toString(), plan.toString().contains("USING INDEX idx_event_%s".formatted(column)), is(true));
            }
        }
    }

    @Test
    void itShouldUseStrictTables() throws SQLException {
        try (java.sql.Connection connection = dataSource.getConnection();
             java.sql.Statement statement = connection.createStatement();
             java.sql.ResultSet resultSet = statement.executeQuery("select name, strict from pragma_table_list where name in ('event', 'event_tag') order by name")) {
            assertThat(resultSet.next(), is(true));
            assertThat(resultSet.getString("name"), is("event"));
            assertThat(resultSet.getInt("strict"), is(1));
            assertThat(resultSet.next(), is(true));
            assertThat(resultSet.getString("name"), is("event_tag"));
            assertThat(resultSet.getInt("strict"), is(1));
        }
    }

    @Test
    void itShouldOptimizeOnConnectionInit() throws SQLException {
        assertThat(dataSource.unwrap(HikariDataSource.class).getConnectionInitSql(), is("PRAGMA optimize=0x10002"));
    }

    @Autowired
    private ThreadPoolTaskExecutor asyncThreadPoolTaskExecutor;

    @Test
    void itShouldLoadProperties() {
        assertThat(applicationProperties.getAsyncExecutor().getMaxPoolSize(), is(1));
        assertThat(applicationProperties.getAsyncExecutor().getQueueCapacity(), is(10_000));
    }

    @Test
    void itShouldUseBoundedAsyncExecutorQueue() {
        assertThat(asyncThreadPoolTaskExecutor.getQueueCapacity(), is(10_000));
        assertThat(asyncThreadPoolTaskExecutor.getThreadPoolExecutor().getRejectedExecutionHandler(),
                is(instanceOf(ThreadPoolExecutor.CallerRunsPolicy.class)));
    }

    @Test
    void itShouldFetchEventByIdSuccessfully0() {
        Signer signer = SimpleSigner.random();

        Event eventMatching = MoreEvents.createFinalizedTextNote(signer, "GM0");
        Event eventNonMatching = MoreEvents.createFinalizedTextNote(signer, "GM1");

        List<Event> events = List.of(eventMatching, eventNonMatching);
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(oks.stream().filter(OkResponse::getSuccess).count(), is((long) events.size()));

        Event fetchedEvent0 = nostrTemplate.fetchEventById(EventId.of(eventMatching))
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(fetchedEvent0, is(eventMatching));
    }
}
