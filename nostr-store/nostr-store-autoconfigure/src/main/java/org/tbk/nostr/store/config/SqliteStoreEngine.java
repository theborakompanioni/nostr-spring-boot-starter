package org.tbk.nostr.store.config;

import com.zaxxer.hikari.HikariDataSource;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.sqlite.SqliteDataSources;
import org.tbk.nostr.store.sqlite.SqliteEventStores;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Writes go through the application's datasource, one at a time. Reads go through a pool of read-only connections if
 * the database is in WAL mode, else through the application's datasource, too.
 */
final class SqliteStoreEngine implements StoreEngine {
    static final String PRODUCT_NAME = "SQLite";

    private final NostrStoreProperties properties;
    private final StoreConfig config;

    SqliteStoreEngine(NostrStoreProperties properties, StoreConfig config) {
        this.properties = properties;
        this.config = config;
    }

    @Override
    public String productName() {
        return PRODUCT_NAME;
    }

    private int readers() {
        return properties.sqlite().readerPoolSize() != null
                ? properties.sqlite().readerPoolSize()
                : SqliteDataSources.defaultReaderPoolSize();
    }

    @Override
    public EventStore open(String url, String username, String password) {
        return SqliteEventStores.open(SqliteDataSources.withDefaultSettings(url), config, readers());
    }

    @Override
    public EventStore open(DataSource dataSource) throws SQLException {
        HikariDataSource pool = Pools.hikari(dataSource);
        String url;
        String journalMode;
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("PRAGMA journal_mode")) {
            url = pool != null && pool.getJdbcUrl() != null ? pool.getJdbcUrl() : connection.getMetaData().getURL();
            journalMode = rows.next() ? rows.getString(1) : null;
        }
        boolean manyConnections = pool != null ? pool.getMaximumPoolSize() != 1 : Pools.isUnpooled(dataSource);
        if (!SqliteDataSources.isFileDatabase(url) && manyConnections) {
            throw new StoreSetupException("An in-memory database works with a pool of one connection only: set 'spring.datasource.hikari.maximum-pool-size' to 1, or use a file");
        }

        if (config.initializeSchema()) {
            SqliteEventStores.migrate(dataSource);
        }
        DataSource reader;
        Runnable onClose;
        if (SqliteDataSources.isFileDatabase(url) && "wal".equals(journalMode)) {
            HikariDataSource readers = SqliteDataSources.reader(url, readers());
            if (pool != null) {
                readers.setDataSourceProperties(pool.getDataSourceProperties());
            }
            reader = readers;
            onClose = readers::close;
        } else {
            reader = Pools.limit(dataSource, properties.maxConnections());
            onClose = () -> {
            };
        }
        return SqliteEventStores.open(dataSource, reader, config, onClose,
                it -> new TransactionalConnectionSource(it, dataSource, TransactionalConnectionSource.Engine.SQLITE, 0));
    }
}
