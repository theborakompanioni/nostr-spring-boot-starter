package org.tbk.nostr.example.relay;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.nips.Nip40;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.IdList;
import org.tbk.nostr.relay.NostrSupport;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.util.MoreEvents;
import org.tbk.nostr.util.MoreTags;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test"})
class NostrRelayEventStoreTest {

    @Autowired
    private NostrSupport nostrSupport;

    @Autowired
    private EventStore eventStore;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void itShouldNotApplySqliteSpecificConnectionInitSql() throws SQLException {
        assertThat(dataSource.unwrap(HikariDataSource.class).getConnectionInitSql(), is(nullValue()));
    }

    @Test
    void itShouldCreateTheSchemaWithASingleMigration() {
        List<Map<String, Object>> migrations = jdbcTemplate.queryForList(
                "select version, success from flyway_schema_history where version is not null order by installed_rank");
        assertThat(migrations, hasSize(1));
        assertThat(migrations.getFirst().get("version"), is("1"));
        assertThat(migrations.getFirst().get("success"), is(true));

        List<Map<String, Object>> columns = jdbcTemplate.queryForList("""
                select table_name, column_name, data_type from information_schema.columns
                where table_schema = current_schema() and table_name = 'event' and column_name in ('id', 'pubkey', 'sig')
                """);
        assertThat(columns, hasSize(3));
        columns.forEach(it -> assertThat(it.toString(), it.get("data_type"), is("bytea")));
    }

    // NIP-01: a limit of zero means no stored events; filters without a limit get the default limit
    @Test
    void itShouldFindNoEventsForFiltersWithLimitZero() {
        Signer signer = SimpleSigner.random();
        Event event = MoreEvents.createFinalizedTextNote(signer, "GM");
        assertThat(nostrSupport.createEvent(event).block().getSuccess(), is(true));

        Filter byAuthor = Filter.newBuilder()
                .setAuthors(IdList.newBuilder().addValues(event.getPubkey()))
                .build();

        assertThat(nostrSupport.findAll(List.of(byAuthor)).collectList().block(), contains(event));
        assertThat(nostrSupport.findAll(List.of(byAuthor.toBuilder().setLimit(0).build())).collectList().block(), is(empty()));
    }

    // NIP-40: the expiration is stored atomically with the event
    @Test
    void itShouldStoreExpirationWhenCreatingEvent() {
        Signer signer = SimpleSigner.random();
        Instant expiresAt = Instant.now().plusSeconds(3600).truncatedTo(ChronoUnit.SECONDS);
        Event event = MoreEvents.finalize(signer, Nip40.expire(Nip1.createTextNote(signer.getPublicKey(), "GM"), expiresAt));

        assertThat(nostrSupport.createEvent(event).block().getSuccess(), is(true));

        assertThat(eventStore.findById(event.getId().toByteArray()).orElseThrow().expiresAt(), is(expiresAt.getEpochSecond()));
    }

    // a huge expiration must not prevent storing the event
    @Test
    void itShouldStoreEventWithHugeExpiration() {
        Signer signer = SimpleSigner.random();
        Event event = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM")
                .addTags(MoreTags.named("expiration", String.valueOf(Instant.MAX.getEpochSecond()))));

        assertThat(nostrSupport.createEvent(event).block().getSuccess(), is(true));

        assertThat(eventStore.findById(event.getId().toByteArray()).orElseThrow().expiresAt(), is(Instant.MAX.getEpochSecond()));
    }
}
