package org.tbk.nostr.store.sqlite;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.IngestResult;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.testing.TestEvents;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SqliteEventStoresTest {
    private static final StoreConfig CONFIG = StoreConfig.builder().build();

    @TempDir
    Path directory;

    private static String pragma(Connection connection, String name) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet value = statement.executeQuery("PRAGMA " + name)) {
            return value.next() ? value.getString(1) : null;
        }
    }

    @Test
    void itShouldApplyTheDefaultSettings() throws SQLException {
        String url = SqliteDataSources.defaultUrl(directory.resolve("defaults.db").toString());
        try (HikariDataSource writer = SqliteDataSources.writer(url); HikariDataSource reader = SqliteDataSources.reader(url, 2)) {
            try (Connection connection = writer.getConnection()) {
                assertThat(pragma(connection, "journal_mode")).isEqualTo("wal");
                // FULL
                assertThat(pragma(connection, "synchronous")).isEqualTo("2");
                assertThat(pragma(connection, "page_size")).isEqualTo("32768");
                assertThat(pragma(connection, "query_only")).isEqualTo("0");
                // INCREMENTAL
                assertThat(pragma(connection, "auto_vacuum")).isEqualTo("2");
            }
            assertThat(writer.getMaximumPoolSize()).isEqualTo(1);
            try (Connection connection = reader.getConnection()) {
                assertThat(pragma(connection, "query_only")).isEqualTo("1");
                try (Statement statement = connection.createStatement()) {
                    assertThatThrownBy(() -> statement.execute("CREATE TABLE x (y)")).isInstanceOf(SQLException.class);
                }
            }
            SqliteDataSources.requireWalMode(writer);
        }
    }

    @Test
    void itShouldUseReaderPoolForFileDatabasesOnly() {
        assertThat(SqliteDataSources.isFileDatabase("jdbc:sqlite:relay.db?journal_mode=WAL")).isTrue();
        assertThat(SqliteDataSources.isFileDatabase("jdbc:sqlite:/var/lib/relay/relay.db")).isTrue();
        // in-memory databases are not shared between connections
        assertThat(SqliteDataSources.isFileDatabase("jdbc:sqlite::memory:")).isFalse();
        assertThat(SqliteDataSources.isFileDatabase("jdbc:sqlite:")).isFalse();
        assertThat(SqliteDataSources.isFileDatabase("jdbc:sqlite:?journal_mode=WAL")).isFalse();
        assertThat(SqliteDataSources.isFileDatabase("jdbc:sqlite:file:test?mode=memory")).isFalse();
        assertThat(SqliteDataSources.isFileDatabase("jdbc:postgresql://localhost:5432/relay")).isFalse();
    }

    @Test
    void itShouldRequireWalModeForTheReaderPool() {
        String url = "jdbc:sqlite:" + directory.resolve("delete.db") + "?journal_mode=DELETE";
        assertThatThrownBy(() -> SqliteEventStores.open(url, CONFIG, 2, true)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("WAL");
    }

    @Test
    void itShouldKeepEventsAcrossRestarts() {
        String url = SqliteDataSources.defaultUrl(directory.resolve("restart.db").toString());
        Event event = TestEvents.event(TestEvents.pubkey(), 1, 100, "x");
        try (EventStore store = SqliteEventStores.open(url, CONFIG)) {
            assertThat(store.ingest(event).isStored()).isTrue();
        }
        try (EventStore store = SqliteEventStores.open(url, CONFIG)) {
            assertThat(store.findById(event.getId().toByteArray())).isPresent();
            assertThat(store.ingest(event).status()).isEqualTo(IngestResult.Status.DUPLICATE);
        }
    }

    @Test
    void itShouldWorkInMemory() {
        try (EventStore store = SqliteEventStores.open("jdbc:sqlite::memory:", CONFIG)) {
            Event event = TestEvents.event(TestEvents.pubkey(), 1, 100, "x");
            assertThat(store.ingest(event).isStored()).isTrue();
            assertThat(store.query(TestEvents.filter().build())).hasSize(1);
        }
    }

    @Test
    void itShouldAcknowledgeOnlyCommittedWrites() throws Exception {
        String url = SqliteDataSources.defaultUrl(directory.resolve("group.db").toString());
        try (EventStore store = SqliteEventStores.open(url, CONFIG); ExecutorService executor = Executors.newFixedThreadPool(32)) {
            List<Future<Boolean>> futures = new ArrayList<>();
            for (int i = 0; i < 2_000; i++) {
                Event event = TestEvents.event(TestEvents.pubkey(), 1, 100 + i, "x");
                // every acknowledged event is visible to readers at once
                futures.add(executor.submit(() -> store.ingest(event).isStored() && store.findById(event.getId().toByteArray()).isPresent()));
            }
            for (Future<Boolean> future : futures) {
                assertThat(future.get()).isTrue();
            }
            assertThat(store.count(List.of(TestEvents.filter().setKinds(TestEvents.kinds(1)).build())).count()).isEqualTo(2_000);
        }
    }
}
