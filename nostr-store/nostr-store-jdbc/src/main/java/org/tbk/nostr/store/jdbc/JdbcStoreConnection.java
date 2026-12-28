package org.tbk.nostr.store.jdbc;

import org.tbk.nostr.store.StoreException;
import org.tbk.nostr.store.spi.StoreConnection;
import org.tbk.nostr.store.spi.StoreStatement;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.Map;

/**
 * A {@link StoreConnection} on a JDBC connection. Not thread-safe: used by one thread at a time.
 */
public final class JdbcStoreConnection implements StoreConnection {
    private final Connection connection;
    private final int queryTimeoutSeconds;
    private final Map<String, JdbcStoreStatement> statements = new HashMap<>();

    /**
     * @param queryTimeoutSeconds the timeout of every statement, zero for none
     */
    public JdbcStoreConnection(Connection connection, int queryTimeoutSeconds) {
        this.connection = connection;
        this.queryTimeoutSeconds = queryTimeoutSeconds;
    }

    @Override
    public StoreStatement prepare(String sql) {
        JdbcStoreStatement statement = statements.get(sql);
        if (statement == null) {
            try {
                statement = new JdbcStoreStatement(connection, connection.prepareStatement(sql));
                if (queryTimeoutSeconds > 0) {
                    statement.setQueryTimeout(queryTimeoutSeconds);
                }
            } catch (SQLException e) {
                throw new StoreException("Could not prepare statement: " + e.getMessage(), e);
            }
            statements.put(sql, statement);
        }
        return statement;
    }

    Connection connection() {
        return connection;
    }
}
