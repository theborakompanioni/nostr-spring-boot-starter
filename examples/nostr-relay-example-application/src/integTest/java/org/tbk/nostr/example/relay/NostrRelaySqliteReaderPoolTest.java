package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.tbk.nostr.example.relay.domain.event.EventEntityService;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.IdList;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.util.MoreEvents;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Sqlite: writes use a single connection, reads use a separate pool of read-only connections (WAL mode), i.e. reads
 * are not blocked by a running write.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "sqlite-test"})
class NostrRelaySqliteReaderPoolTest {

    @Autowired
    private EventEntityService eventEntityService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private PlatformTransactionManager transactionManager;

    private TransactionTemplate transaction(boolean readOnly) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setReadOnly(readOnly);
        return template;
    }

    private static Event randomEvent() {
        Signer signer = SimpleSigner.random();
        return MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM"));
    }

    @Test
    void itShouldUseReadOnlyConnectionsForReadOnlyTransactions() {
        assertThat(transaction(true).execute(status -> jdbcTemplate.queryForObject("PRAGMA query_only", Integer.class)), is(1));
        assertThat(transaction(false).execute(status -> jdbcTemplate.queryForObject("PRAGMA query_only", Integer.class)), is(0));
        // outside of transactions (e.g. migrations)
        assertThat(jdbcTemplate.queryForObject("PRAGMA query_only", Integer.class), is(0));
    }

    @Test
    void itShouldRefuseWritesInReadOnlyTransactions() {
        Exception e = assertThrows(Exception.class, () -> transaction(true).executeWithoutResult(status ->
                jdbcTemplate.update("update event set deleted_at = 1 where 1 = 0")));
        assertThat(e.getMessage(), containsString("SQLITE_READONLY"));
    }

    @Test
    void itShouldReadWhileWriting() throws Exception {
        Event stored = randomEvent();
        eventEntityService.createEvent(stored);

        Event pending = randomEvent();
        CountDownLatch written = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> write = CompletableFuture.runAsync(() -> transaction(false).executeWithoutResult(status -> {
            eventEntityService.createEvent(pending);
            // the write lock of sqlite is held from the first write until commit
            status.flush();
            written.countDown();
            try {
                assertThat(release.await(30, TimeUnit.SECONDS), is(true));
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }));
        try {
            assertThat(written.await(30, TimeUnit.SECONDS), is(true));

            // the single writer connection is in use: reads must not wait for it
            Filter filter = Filter.newBuilder().setIds(IdList.newBuilder()
                    .addValues(stored.getId())
                    .addValues(pending.getId())).build();
            List<?> found = CompletableFuture.supplyAsync(() -> eventEntityService.findAll(List.of(filter)))
                    .get(5, TimeUnit.SECONDS);

            // uncommitted writes are not visible
            assertThat(found, hasSize(1));
        } finally {
            release.countDown();
        }
        write.get(30, TimeUnit.SECONDS);

        assertThat(eventEntityService.findAll(List.of(Filter.newBuilder().setIds(IdList.newBuilder()
                .addValues(pending.getId())).build())), hasSize(1));
    }

    @Test
    void itShouldReadInParallel() throws Exception {
        Event stored = randomEvent();
        eventEntityService.createEvent(stored);
        Filter filter = Filter.newBuilder().setIds(IdList.newBuilder().addValues(stored.getId())).build();

        CountDownLatch reading = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Void> read = CompletableFuture.runAsync(() -> transaction(true).executeWithoutResult(status -> {
            assertThat(eventEntityService.findAll(List.of(filter)), hasSize(1));
            reading.countDown();
            try {
                assertThat(release.await(30, TimeUnit.SECONDS), is(true));
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        }));
        try {
            assertThat(reading.await(30, TimeUnit.SECONDS), is(true));
            // another read and a write while a read transaction is open
            assertThat(CompletableFuture.supplyAsync(() -> eventEntityService.findAll(List.of(filter))).get(5, TimeUnit.SECONDS), hasSize(1));
            CompletableFuture.runAsync(() -> eventEntityService.createEvent(randomEvent())).get(5, TimeUnit.SECONDS);
        } finally {
            release.countDown();
        }
        read.get(30, TimeUnit.SECONDS);
    }
}
