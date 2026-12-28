package org.tbk.nostr.store.postgres;

import com.zaxxer.hikari.HikariDataSource;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Listener connections with all settings of a Hikari pool: taken from a pool of their own, of one connection.
 */
public final class HikariListenerConnections implements PostgresListenerConnections, AutoCloseable {
    private static final String POOL_NAME = "NostrStorePostgresListener";

    private final HikariDataSource pool;
    private final HikariDataSource listener = new HikariDataSource();

    /**
     * Copies the settings of the pool.
     *
     * @param pool the pool of the store
     */
    public HikariListenerConnections(HikariDataSource pool) {
        this.pool = pool;
        pool.copyStateTo(listener);
        listener.setPoolName(POOL_NAME);
        listener.setMaximumPoolSize(1);
        // the connection stays taken
        listener.setLeakDetectionThreshold(0);
    }

    @Override
    public Connection call() throws SQLException {
        // the credentials of the pool may have changed
        listener.setCredentials(pool.getCredentials());
        return listener.getConnection();
    }

    @Override
    public void close() {
        listener.close();
    }
}
