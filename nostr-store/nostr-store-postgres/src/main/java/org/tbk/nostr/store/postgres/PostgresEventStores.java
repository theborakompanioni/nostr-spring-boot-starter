package org.tbk.nostr.store.postgres;

import com.zaxxer.hikari.HikariDataSource;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.jdbc.StoreSchema;

import javax.sql.DataSource;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.util.HexFormat;
import java.util.concurrent.Callable;

/**
 * Opens stores on Postgres.
 */
public final class PostgresEventStores {
    public static final String MIGRATIONS = "classpath:org/tbk/nostr/store/migration/postgres";
    public static final String POOL_NAME = "NostrStorePostgres";
    public static final int DEFAULT_POOL_SIZE = 10;

    private PostgresEventStores() {
        throw new UnsupportedOperationException();
    }

    /**
     * Opens the store with its own pool and listener connection, migrating its schema unless
     * {@link StoreConfig#initializeSchema()} is off.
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
            return open(dataSource, () -> DriverManager.getConnection(url, username, password), config, settings, dataSource::close);
        } catch (RuntimeException e) {
            dataSource.close();
            throw e;
        }
    }

    /**
     * Opens a store on an existing pool, migrating its schema unless {@link StoreConfig#initializeSchema()} is off.
     *
     * @param listenerConnections opens the dedicated listener connection: not from the pool, and not through a
     *                            transaction-mode pooler, e.g. {@link HikariListenerConnections}; unused if live
     *                            delivery is off
     * @param onClose             run on close, e.g. to close the pool
     */
    public static PostgresEventStore open(DataSource dataSource, Callable<Connection> listenerConnections,
                                          StoreConfig config, PostgresStoreSettings settings, Runnable onClose) {
        if (config.initializeSchema()) {
            migrate(dataSource);
        }
        String instanceId = settings.liveDelivery() ? newInstanceId() : null;
        return new PostgresEventStore(new PostgresDialect(),
                new PostgresConnectionSource(dataSource, queryTimeoutSeconds(config.queryTimeoutMs()), onClose),
                config,
                !settings.liveDelivery() ? null : new PostgresNotifier(dataSource, instanceId),
                !settings.liveDelivery() ? null : consumer -> new PostgresLiveDelivery(listenerConnections, instanceId,
                        settings.catchUpWindow(), settings.reconnectDelayMs(), settings.listenerTimeoutMs(), config.clock(), consumer));
    }

    // the driver counts in seconds, and zero is no timeout: rounded up
    static int queryTimeoutSeconds(long queryTimeoutMs) {
        return (int) Math.ceil(queryTimeoutMs / 1000.0);
    }

    /**
     * Applies the pending migrations of the store's schema.
     */
    public static void migrate(DataSource dataSource) {
        StoreSchema.migrate(dataSource, MIGRATIONS);
    }

    private static String newInstanceId() {
        byte[] id = new byte[8];
        new SecureRandom().nextBytes(id);
        return HexFormat.of().formatHex(id);
    }
}
