package org.tbk.nostr.store.sqlite;

import com.zaxxer.hikari.HikariDataSource;
import org.tbk.nostr.store.DefaultEventStore;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.jdbc.StoreSchema;
import org.tbk.nostr.store.spi.ConnectionSource;

import javax.sql.DataSource;
import java.util.function.UnaryOperator;

/**
 * Opens stores on SQLite.
 */
public final class SqliteEventStores {
    public static final String MIGRATIONS = "classpath:org/tbk/nostr/store/migration/sqlite";
    public static final int DEFAULT_MAX_GROUP_SIZE = 256;

    private SqliteEventStores() {
        throw new UnsupportedOperationException();
    }

    /**
     * Opens the database of the given url with the store's own pools, see {@link #open(String, StoreConfig, int)}. File databases
     * must be in WAL mode, see {@link SqliteDataSources#defaultUrl(String)}.
     *
     * @param url a sqlite-jdbc url
     */
    public static DefaultEventStore open(String url, StoreConfig config) {
        return open(url, config, SqliteDataSources.defaultReaderPoolSize());
    }

    /**
     * Opens the store with its own pools, migrating its schema unless {@link StoreConfig#initializeSchema()} is off.
     *
     * @param readerPoolSize the number of read-only connections (file databases only)
     */
    public static DefaultEventStore open(String url, StoreConfig config, int readerPoolSize) {
        HikariDataSource writer = SqliteDataSources.writer(url);
        try {
            return open(writer, url, config, readerPoolSize, writer::close);
        } catch (RuntimeException e) {
            writer.close();
            throw e;
        }
    }

    /**
     * Opens a store that writes through an existing pool and reads through its own (file databases only),
     * migrating its schema unless {@link StoreConfig#initializeSchema()} is off.
     *
     * @param writer         a pool of a single connection
     * @param url            the sqlite-jdbc url of the writer
     * @param readerPoolSize the number of read-only connections
     * @param onClose        run on close, e.g. to close the writer
     */
    public static DefaultEventStore open(DataSource writer, String url, StoreConfig config, int readerPoolSize, Runnable onClose) {
        if (config.initializeSchema()) {
            migrate(writer);
        }
        if (!SqliteDataSources.isFileDatabase(url)) {
            return open(writer, null, config, onClose);
        }
        SqliteDataSources.requireWalMode(writer);
        HikariDataSource reader = SqliteDataSources.reader(url, readerPoolSize);
        return open(writer, reader, config, () -> {
            reader.close();
            onClose.run();
        });
    }

    /**
     * Opens a store on existing pools. The schema must exist.
     *
     * @param writer a pool of a single connection
     * @param reader a pool of read-only connections, or {@code null} to read through the writer
     */
    public static DefaultEventStore open(DataSource writer, DataSource reader, StoreConfig config, Runnable onClose) {
        return open(writer, reader, config, onClose, UnaryOperator.identity());
    }

    /**
     * Same as {@link #open(DataSource, DataSource, StoreConfig, Runnable)}, with another source of connections.
     *
     * @param decorator wraps the source of connections, e.g. to take part in transactions of the application
     */
    public static DefaultEventStore open(DataSource writer, DataSource reader, StoreConfig config, Runnable onClose,
                                         UnaryOperator<ConnectionSource> decorator) {
        return new DefaultEventStore(new SqliteDialect(),
                decorator.apply(new SqliteConnectionSource(writer, reader, DEFAULT_MAX_GROUP_SIZE, onClose)), config);
    }

    /**
     * Applies the pending migrations of the store's schema.
     */
    public static void migrate(DataSource dataSource) {
        StoreSchema.migrate(dataSource, MIGRATIONS);
    }
}
