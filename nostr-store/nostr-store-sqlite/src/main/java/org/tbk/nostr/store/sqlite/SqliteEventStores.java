package org.tbk.nostr.store.sqlite;

import com.zaxxer.hikari.HikariDataSource;
import org.tbk.nostr.store.DefaultEventStore;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.StoreException;
import org.tbk.nostr.store.jdbc.JdbcSchema;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * Opens stores on SQLite.
 */
public final class SqliteEventStores {
    public static final int DEFAULT_MAX_GROUP_SIZE = 256;

    private SqliteEventStores() {
        throw new UnsupportedOperationException();
    }

    /**
     * Opens (and creates, if missing) the database of the given url with the store's own pools. File databases
     * must be in WAL mode, see {@link SqliteDataSources#defaultUrl(String)}.
     *
     * @param url a sqlite-jdbc url
     */
    public static DefaultEventStore open(String url, StoreConfig config) {
        return open(url, config, SqliteDataSources.defaultReaderPoolSize(), true);
    }

    /**
     * @param readerPoolSize the number of read-only connections (file databases only)
     * @param createSchema   whether to create the schema if it is missing
     */
    public static DefaultEventStore open(String url, StoreConfig config, int readerPoolSize, boolean createSchema) {
        HikariDataSource writer = SqliteDataSources.writer(url);
        HikariDataSource reader = null;
        try {
            if (createSchema) {
                createSchemaIfMissing(writer, config.clientMode());
            }
            if (SqliteDataSources.isFileDatabase(url)) {
                SqliteDataSources.requireWalMode(writer);
                reader = SqliteDataSources.reader(url, readerPoolSize);
            }
        } catch (RuntimeException e) {
            writer.close();
            throw e;
        }
        HikariDataSource readerOrNull = reader;
        return open(writer, reader, config, () -> {
            if (readerOrNull != null) {
                readerOrNull.close();
            }
            writer.close();
        });
    }

    /**
     * Opens a store on existing pools. The schema must exist.
     *
     * @param writer a pool of a single connection
     * @param reader a pool of read-only connections, or {@code null} to read through the writer
     */
    public static DefaultEventStore open(DataSource writer, DataSource reader, StoreConfig config, Runnable onClose) {
        return new DefaultEventStore(new SqliteDialect(),
                new SqliteConnectionSource(writer, reader, DEFAULT_MAX_GROUP_SIZE, onClose), config);
    }

    public static void createSchemaIfMissing(DataSource dataSource, boolean clientMode) {
        try (Connection connection = dataSource.getConnection()) {
            JdbcSchema.createIfMissing(connection, new SqliteDialect(), clientMode);
        } catch (SQLException e) {
            throw new StoreException("Could not create the schema: " + e.getMessage(), e);
        }
    }
}
