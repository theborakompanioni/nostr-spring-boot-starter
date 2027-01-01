package org.tbk.nostr.store.postgres;

import org.tbk.nostr.store.StoreException;
import org.tbk.nostr.store.jdbc.JdbcAutoCommit;
import org.tbk.nostr.store.jdbc.JdbcConnections;
import org.tbk.nostr.store.spi.ConnectionSource;
import org.tbk.nostr.store.spi.StoreConnection;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.function.Function;

/**
 * Reads and writes use connections of one pool. Writes run in a {@code READ COMMITTED} transaction.
 */
public final class PostgresConnectionSource implements ConnectionSource {
    private final DataSource dataSource;
    private final JdbcConnections connections;
    private final Runnable onClose;

    /**
     * @param queryTimeoutSeconds the timeout of every statement, zero for none
     * @param onClose             run on close, e.g. to close the pool
     */
    public PostgresConnectionSource(DataSource dataSource, int queryTimeoutSeconds, Runnable onClose) {
        this.dataSource = dataSource;
        this.connections = new JdbcConnections(queryTimeoutSeconds);
        this.onClose = onClose;
    }

    @Override
    public <T> T read(Function<StoreConnection, T> work) {
        try (Connection connection = dataSource.getConnection(); JdbcAutoCommit ignored = JdbcAutoCommit.on(connection)) {
            return work.apply(connections.of(connection));
        } catch (SQLException e) {
            throw new StoreException("Could not read: " + e.getMessage(), e);
        }
    }

    @Override
    public <T> T write(Function<StoreConnection, T> work) {
        try (Connection connection = dataSource.getConnection()) {
            boolean autoCommit = connection.getAutoCommit();
            if (autoCommit) {
                connection.setAutoCommit(false);
            }
            try {
                T result = work.apply(connections.of(connection));
                connection.commit();
                return result;
            } catch (RuntimeException | Error | SQLException e) {
                connection.rollback();
                throw e;
            } finally {
                if (autoCommit) {
                    connection.setAutoCommit(true);
                }
            }
        } catch (SQLException e) {
            throw new StoreException("Could not write: " + e.getMessage(), e);
        }
    }

    @Override
    public void close() {
        onClose.run();
    }
}
