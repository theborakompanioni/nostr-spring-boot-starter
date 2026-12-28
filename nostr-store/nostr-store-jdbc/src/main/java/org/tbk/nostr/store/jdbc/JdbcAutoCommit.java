package org.tbk.nostr.store.jdbc;

import java.sql.Connection;
import java.sql.SQLException;

/**
 * Lets a connection commit by itself until closed, whatever its pool hands out: statements run on the physical
 * connection, where a pool does not see a transaction they leave open.
 */
public final class JdbcAutoCommit implements AutoCloseable {
    private final Connection pooled;
    private final boolean before;

    private JdbcAutoCommit(Connection pooled, boolean before) {
        this.pooled = pooled;
        this.before = before;
    }

    /**
     * Switches the connection to commit by itself, if it does not.
     *
     * @param pooled a connection of a pool
     * @return restores the connection when closed
     * @throws SQLException if the connection cannot be switched
     */
    public static JdbcAutoCommit on(Connection pooled) throws SQLException {
        boolean before = pooled.getAutoCommit();
        if (!before) {
            pooled.setAutoCommit(true);
        }
        return new JdbcAutoCommit(pooled, before);
    }

    @Override
    public void close() throws SQLException {
        if (!before) {
            pooled.setAutoCommit(false);
        }
    }
}
