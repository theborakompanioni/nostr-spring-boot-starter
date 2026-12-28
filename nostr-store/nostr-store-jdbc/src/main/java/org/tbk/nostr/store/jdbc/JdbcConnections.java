package org.tbk.nostr.store.jdbc;

import org.tbk.nostr.store.StoreException;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Keeps one {@link JdbcStoreConnection} (and its prepared statements) per physical connection, also if the
 * connection is borrowed from a pool again and again.
 */
public final class JdbcConnections {
    private static final int PURGE_THRESHOLD = 16;

    private final int queryTimeoutSeconds;
    private final Map<Connection, JdbcStoreConnection> connections = new IdentityHashMap<>();

    /**
     * @param queryTimeoutSeconds the timeout of every statement, zero for none
     */
    public JdbcConnections(int queryTimeoutSeconds) {
        this.queryTimeoutSeconds = queryTimeoutSeconds;
    }

    /**
     * @param pooled a connection, possibly a proxy of a pool
     */
    public JdbcStoreConnection of(Connection pooled) {
        try {
            // statements are prepared on the physical connection: a pool would close them with its proxy
            Connection physical = pooled.isWrapperFor(Connection.class) ? pooled.unwrap(Connection.class) : pooled;
            synchronized (connections) {
                JdbcStoreConnection connection = connections.get(physical);
                if (connection == null) {
                    if (connections.size() >= PURGE_THRESHOLD) {
                        connections.keySet().removeIf(JdbcConnections::isClosed);
                    }
                    connection = new JdbcStoreConnection(physical, queryTimeoutSeconds);
                    connections.put(physical, connection);
                }
                return connection;
            }
        } catch (SQLException e) {
            throw new StoreException("Could not access connection: " + e.getMessage(), e);
        }
    }

    private static boolean isClosed(Connection connection) {
        try {
            return connection.isClosed();
        } catch (SQLException e) {
            return true;
        }
    }
}
