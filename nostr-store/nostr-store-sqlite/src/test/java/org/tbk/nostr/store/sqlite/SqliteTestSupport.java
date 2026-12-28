package org.tbk.nostr.store.sqlite;

import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.testing.StoreTestSupport;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * A new database file per store, in WAL mode with a separate reader pool (like production).
 */
final class SqliteTestSupport implements StoreTestSupport {
    private final Path directory;
    private String url;

    SqliteTestSupport() {
        try {
            this.directory = Files.createTempDirectory(Path.of("build"), "sqlite-store-test");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    String url() {
        return url;
    }

    @Override
    public EventStore open(StoreConfig config) {
        url = "jdbc:sqlite:" + directory.resolve(System.nanoTime() + ".db") + "?journal_mode=WAL&synchronous=NORMAL&temp_store=MEMORY&busy_timeout=5000";
        return SqliteEventStores.open(url, config);
    }

    @Override
    public EventStore reopen(StoreConfig config) {
        return SqliteEventStores.open(url, config);
    }

    @Override
    public void execute(String sql) {
        try (Connection connection = DriverManager.getConnection(url);
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void refuseTagsOfKind(int kind) {
        execute("CREATE TRIGGER refuse_tags BEFORE INSERT ON nostr_store_event_tag WHEN NEW.kind = " + kind
                + " BEGIN SELECT RAISE(ABORT, 'refused'); END");
    }

    @Override
    public long countRows(String table) {
        try (Connection connection = DriverManager.getConnection(url);
             Statement statement = connection.createStatement();
             ResultSet count = statement.executeQuery("SELECT count(*) FROM " + table)) {
            return count.next() ? count.getLong(1) : 0;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
