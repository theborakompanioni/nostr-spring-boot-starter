package org.tbk.nostr.store.postgres;

import com.zaxxer.hikari.HikariDataSource;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.StoreException;
import org.tbk.nostr.store.jdbc.JdbcSchema;

import javax.sql.DataSource;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.concurrent.Callable;

/**
 * Opens stores on Postgres.
 */
public final class PostgresEventStores {
    public static final String POOL_NAME = "NostrStorePostgres";
    public static final int DEFAULT_POOL_SIZE = 10;

    private PostgresEventStores() {
        throw new UnsupportedOperationException();
    }

    /**
     * Opens (and creates, if missing) the store with its own pool and listener connection.
     */
    public static PostgresEventStore open(String url, String username, String password, StoreConfig config,
                                          PostgresStoreSettings settings) {
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(url);
        dataSource.setUsername(username);
        dataSource.setPassword(password);
        dataSource.setPoolName(POOL_NAME);
        dataSource.setMaximumPoolSize(DEFAULT_POOL_SIZE);
        try {
            createSchemaIfMissing(dataSource, config.clientMode());
        } catch (RuntimeException e) {
            dataSource.close();
            throw e;
        }
        return open(dataSource, () -> DriverManager.getConnection(url, username, password), config, settings, dataSource::close);
    }

    /**
     * Opens a store on an existing pool. The schema must exist.
     *
     * @param listenerConnections opens the dedicated listener connection: not from the pool, and not through a
     *                            transaction-mode pooler; unused if live delivery is off
     * @param onClose             run on close, e.g. to close the pool
     */
    public static PostgresEventStore open(DataSource dataSource, Callable<Connection> listenerConnections,
                                          StoreConfig config, PostgresStoreSettings settings, Runnable onClose) {
        String instanceId = settings.liveDelivery() ? newInstanceId() : null;
        return new PostgresEventStore(new PostgresDialect(),
                new PostgresConnectionSource(dataSource, settings.queryTimeoutSeconds(), onClose),
                config,
                !settings.liveDelivery() ? null : new PostgresNotifier(dataSource, instanceId),
                !settings.liveDelivery() ? null : consumer -> new PostgresLiveDelivery(listenerConnections, instanceId,
                        settings.catchUpWindow(), settings.reconnectDelayMs(), config.clock(), consumer));
    }

    public static void createSchemaIfMissing(DataSource dataSource, boolean clientMode) {
        try (Connection connection = dataSource.getConnection()) {
            JdbcSchema.createIfMissing(connection, new PostgresDialect(), clientMode);
        } catch (SQLException e) {
            throw new StoreException("Could not create the schema: " + e.getMessage(), e);
        }
    }

    private static String newInstanceId() {
        byte[] id = new byte[8];
        new SecureRandom().nextBytes(id);
        return HexFormat.of().formatHex(id);
    }
}
