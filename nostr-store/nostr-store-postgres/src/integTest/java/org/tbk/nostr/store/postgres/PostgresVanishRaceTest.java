package org.tbk.nostr.store.postgres;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.IngestResult;
import org.tbk.nostr.store.IngestResult.Status;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.internal.Sql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.tbk.nostr.store.testing.TestEvents.*;

/**
 * Requests to vanish against writes of other transactions, held open with a second connection.
 */
class PostgresVanishRaceTest {
    private static final long HOUR_MS = 3_600_000;
    private static final long NOW = System.currentTimeMillis() / 1000;

    private final PostgresTestSupport support = new PostgresTestSupport();

    private EventStore store;

    @AfterEach
    void close() {
        if (store != null) {
            store.close();
        }
    }

    private static byte[] pubkey(int firstByte) {
        byte[] pubkey = org.tbk.nostr.store.testing.TestEvents.pubkey();
        pubkey[0] = (byte) firstByte;
        return pubkey;
    }

    private List<String> idsOf(byte[] author) {
        return store.query(List.of(filter().setAuthors(ids(author)).setLimit(100).build())).stream()
                .map(it -> idHex(it.toEvent()))
                .toList();
    }

    private void awaitVanished() throws InterruptedException {
        awaitNoRows("nostr_store_vanish WHERE pending = 1");
    }

    private void awaitNoRows(String table) throws InterruptedException {
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (support.countRows(table) > 0) {
            assertThat(System.nanoTime()).as("still rows in " + table).isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    /**
     * Waits until that many sessions of the database wait for a lock.
     */
    private void awaitWaitingForLocks(int sessions) throws InterruptedException {
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (support.countRows("pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'") < sessions) {
            assertThat(System.nanoTime()).as("%d sessions wait for a lock", sessions).isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    // e.g. the purge of expired events, which does not wait for the author
    @Test
    void itShouldNotFinishARequestToVanishIfEventsWereDeletedByOthersMeanwhile() throws Exception {
        store = support.open(StoreConfig.builder().deleteChunkSize(5).vanishCheckIntervalMs(HOUR_MS).build());
        byte[] author = org.tbk.nostr.store.testing.TestEvents.pubkey();
        List<Event> events = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            events.add(event(author, 1, NOW - 100 + i, "note " + i));
        }
        store.ingestAll(events);

        try (Connection other = support.connect()) {
            other.setAutoCommit(false);
            // one of the events the request finds first
            long seq;
            try (PreparedStatement select = other.prepareStatement(Sql.VANISH_AUTHOR_EVENTS)) {
                select.setBytes(1, author);
                select.setLong(2, NOW);
                select.setInt(3, 5);
                try (ResultSet rows = select.executeQuery()) {
                    assertThat(rows.next()).isTrue();
                    seq = rows.getLong(1);
                }
            }
            try (Statement delete = other.createStatement()) {
                assertThat(delete.executeUpdate("DELETE FROM nostr_store_event WHERE seq = " + seq)).isEqualTo(1);
            }

            CompletableFuture<IngestResult> vanish = CompletableFuture.supplyAsync(() -> store.ingest(event(author, 62, NOW, "bye")));
            // for the event deleted by the other transaction
            awaitWaitingForLocks(1);
            assertThat(vanish).isNotDone();
            other.commit();

            assertThat(vanish.get(10, TimeUnit.SECONDS).status()).isEqualTo(Status.STORED);
        }

        awaitVanished();
        assertThat(idsOf(author)).isEmpty();
        assertThat(support.countRows("nostr_store_event")).isZero();
    }

    @Test
    void itShouldNotKeepAGiftWrapStoredWhileItsRecipientVanishes() throws Exception {
        store = support.open(StoreConfig.builder().vanishCheckIntervalMs(HOUR_MS).build());
        byte[] recipient = org.tbk.nostr.store.testing.TestEvents.pubkey();
        Event wrap = event(org.tbk.nostr.store.testing.TestEvents.pubkey(), 1059, NOW - 100, "wrapped", tag("p", hex(recipient)));

        CompletableFuture<IngestResult> wrapped;
        CompletableFuture<IngestResult> vanish;
        try (Connection other = support.connect()) {
            other.setAutoCommit(false);
            // an uncommitted event with the id of the wrap: storing the wrap waits for it, after all its checks
            try (PreparedStatement insert = other.prepareStatement("""
                    INSERT INTO nostr_store_event (created_at, first_seen_at, kind, id, pubkey, sig, tags, content)
                    VALUES (1, 1, 1, ?, ?, ?, '[]', '""')""")) {
                insert.setBytes(1, wrap.getId().toByteArray());
                insert.setBytes(2, new byte[32]);
                insert.setBytes(3, new byte[64]);
                insert.executeUpdate();
            }

            wrapped = CompletableFuture.supplyAsync(() -> store.ingest(wrap));
            awaitWaitingForLocks(1);
            assertThat(wrapped).isNotDone();
            // the request waits for the wrap: its recipient is locked
            vanish = CompletableFuture.supplyAsync(() -> store.ingest(event(recipient, 62, NOW, "bye")));
            awaitWaitingForLocks(2);
            assertThat(vanish).isNotDone();
            other.rollback();
        }

        assertThat(wrapped.get(10, TimeUnit.SECONDS).status()).isIn(Status.STORED, Status.VANISHED);
        assertThat(vanish.get(10, TimeUnit.SECONDS).status()).isEqualTo(Status.STORED);
        awaitVanished();
        assertThat(support.countRows("nostr_store_event")).isZero();
        assertThat(support.countRows("nostr_store_event_tag")).isZero();
        assertThat(store.ingest(wrap).status()).isEqualTo(Status.VANISHED);
    }

    @Test
    void itShouldFinishOtherRequestsToVanishIfOneFails() throws Exception {
        store = support.open(StoreConfig.builder().deleteChunkSize(2).vanishCheckIntervalMs(100).build());
        // the failing one is found first
        byte[] failing = pubkey(0x00);
        byte[] other = pubkey(0xff);
        List<Event> events = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            events.add(event(failing, 1, NOW - 100 + i, "note " + i));
            events.add(event(other, 1, NOW - 100 + i, "note " + i));
        }
        store.ingestAll(events);

        support.execute("""
                CREATE FUNCTION fail() RETURNS trigger AS $$ BEGIN RAISE EXCEPTION 'test'; END $$ LANGUAGE plpgsql""");
        support.execute("CREATE TRIGGER fail BEFORE DELETE ON nostr_store_event FOR EACH ROW WHEN (OLD.pubkey = '\\x%s') EXECUTE FUNCTION fail()"
                .formatted(hex(failing)));
        for (byte[] pubkey : List.of(failing, other)) {
            support.execute("INSERT INTO nostr_store_vanish (pubkey, until, pending) VALUES ('\\x%s', %d, 1)".formatted(hex(pubkey), NOW));
        }

        awaitNoRows("nostr_store_vanish WHERE pending = 1 AND pubkey = '\\x%s'".formatted(hex(other)));
        assertThat(idsOf(other)).isEmpty();
        assertThat(idsOf(failing)).hasSize(5);
        assertThat(support.countRows("nostr_store_vanish WHERE pending = 1")).isEqualTo(1);

        // it is tried again
        support.execute("DROP TRIGGER fail ON nostr_store_event");
        awaitVanished();
        assertThat(support.countRows("nostr_store_event")).isZero();
    }
}
