package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.IdList;
import org.tbk.nostr.relay.NostrSupport;
import org.tbk.nostr.util.MoreEvents;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

/**
 * Sqlite: writes use the single connection of the datasource, reads use the store's pool of read-only connections
 * (WAL mode), i.e. reads are not blocked by a running write.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "sqlite-test"})
class NostrRelaySqliteReaderPoolTest {

    @Autowired
    private NostrSupport nostrSupport;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static Event randomEvent() {
        Signer signer = SimpleSigner.random();
        return MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM"));
    }

    private List<Event> find(Event... events) {
        IdList.Builder ids = IdList.newBuilder();
        for (Event event : events) {
            ids.addValues(event.getId());
        }
        return nostrSupport.findAll(List.of(Filter.newBuilder().setIds(ids).build())).collectList().block();
    }

    @Test
    void itShouldCreateTheSchemaWithASingleMigration() {
        List<Map<String, Object>> migrations = jdbcTemplate.queryForList(
                "select version, success from flyway_schema_history where version is not null order by installed_rank");
        assertThat(migrations, hasSize(1));
        assertThat(migrations.getFirst().get("version"), is("1"));
        assertThat(jdbcTemplate.queryForObject("PRAGMA journal_mode", String.class), is("wal"));
        // the datasource is the writer
        assertThat(jdbcTemplate.queryForObject("PRAGMA query_only", Integer.class), is(0));
    }

    @Test
    void itShouldReadWhileWriting() throws Exception {
        Event stored = randomEvent();
        assertThat(nostrSupport.createEvent(stored).block().getSuccess(), is(true));

        CompletableFuture<?> pendingWrite;
        Event pending = randomEvent();
        // the single writer connection is in use and holds the write lock of sqlite: reads must not wait for it
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (Statement statement = connection.createStatement()) {
                statement.executeUpdate("create table reader_pool_test (x)");
                assertThat(CompletableFuture.supplyAsync(() -> find(stored)).get(5, TimeUnit.SECONDS), contains(stored));

                // a write waits for the connection, and is not visible before it is committed
                pendingWrite = CompletableFuture.supplyAsync(() -> nostrSupport.createEvent(pending).block());
                assertThat(CompletableFuture.supplyAsync(() -> find(stored, pending)).get(5, TimeUnit.SECONDS), contains(stored));
            } finally {
                connection.rollback();
                connection.setAutoCommit(true);
            }
        }
        pendingWrite.get(30, TimeUnit.SECONDS);
        assertThat(find(pending), contains(pending));
    }

    @Test
    void itShouldReadInParallel() throws Exception {
        Event stored = randomEvent();
        assertThat(nostrSupport.createEvent(stored).block().getSuccess(), is(true));

        List<CompletableFuture<List<Event>>> reads = IntStream.range(0, 16)
                .mapToObj(i -> CompletableFuture.supplyAsync(() -> find(stored)))
                .toList();
        CompletableFuture<?> write = CompletableFuture.runAsync(() -> nostrSupport.createEvent(randomEvent()).block());

        for (CompletableFuture<List<Event>> read : reads) {
            assertThat(read.get(10, TimeUnit.SECONDS), contains(stored));
        }
        write.get(10, TimeUnit.SECONDS);
    }
}
