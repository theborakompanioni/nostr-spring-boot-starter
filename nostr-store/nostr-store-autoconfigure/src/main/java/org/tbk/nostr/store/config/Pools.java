package org.tbk.nostr.store.config;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.jdbc.datasource.AbstractDriverBasedDataSource;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import javax.sql.DataSource;
import java.sql.SQLException;

/**
 * What the store knows about the connection pool of the application, and how much of it the store takes.
 */
final class Pools {
    private static final int DEFAULT_MAX_CONNECTIONS = 4;
    private static final long DEFAULT_TIMEOUT_MS = 30_000;

    private Pools() {
        throw new UnsupportedOperationException();
    }

    /**
     * @return the pool behind the datasource, or {@code null} if it is of another kind
     */
    static HikariDataSource hikari(DataSource dataSource) throws SQLException {
        return dataSource.isWrapperFor(HikariDataSource.class) ? dataSource.unwrap(HikariDataSource.class) : null;
    }

    /**
     * @param maxConnections the setting, or {@code null} for half of the pool
     */
    static LimitedDataSource limit(DataSource dataSource, Integer maxConnections) throws SQLException {
        int limit = DEFAULT_MAX_CONNECTIONS;
        long timeoutMs = DEFAULT_TIMEOUT_MS;
        HikariDataSource pool = hikari(dataSource);
        if (pool != null) {
            limit = Math.max(1, pool.getMaximumPoolSize() / 2);
            timeoutMs = pool.getConnectionTimeout();
        }
        return new LimitedDataSource(dataSource, maxConnections != null ? maxConnections : limit, timeoutMs);
    }

    /**
     * Whether each call opens a new connection.
     */
    static boolean isUnpooled(DataSource dataSource) {
        return dataSource instanceof AbstractDriverBasedDataSource && !(dataSource instanceof SingleConnectionDataSource);
    }
}
