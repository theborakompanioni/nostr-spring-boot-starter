package org.tbk.nostr.store.config;

import org.springframework.jdbc.datasource.DelegatingDataSource;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Takes a limited number of connections at a time: the others of the pool are left to the application.
 */
final class LimitedDataSource extends DelegatingDataSource {
    private final int maxConnections;
    private final long timeoutMs;
    private final Semaphore permits;

    /**
     * @param timeoutMs how long to wait for one of the connections
     */
    LimitedDataSource(DataSource target, int maxConnections, long timeoutMs) {
        super(target);
        this.maxConnections = maxConnections;
        this.timeoutMs = timeoutMs;
        this.permits = new Semaphore(maxConnections, true);
    }

    int maxConnections() {
        return maxConnections;
    }

    @Override
    public Connection getConnection() throws SQLException {
        try {
            if (!permits.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS)) {
                throw new SQLTransientConnectionException("All connections of the nostr store are in use (org.tbk.nostr.store.max-connections=%d), waited %d ms"
                        .formatted(maxConnections, timeoutMs));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SQLTransientConnectionException("Interrupted while waiting for a connection of the nostr store", e);
        }
        boolean opened = false;
        try {
            Connection connection = releasing(super.getConnection());
            opened = true;
            return connection;
        } finally {
            if (!opened) {
                permits.release();
            }
        }
    }

    @Override
    public Connection getConnection(String username, String password) throws SQLException {
        throw new UnsupportedOperationException();
    }

    private Connection releasing(Connection connection) {
        AtomicBoolean released = new AtomicBoolean();
        return (Connection) Proxy.newProxyInstance(LimitedDataSource.class.getClassLoader(), new Class<?>[]{Connection.class}, (proxy, method, args) -> {
            try {
                return method.invoke(connection, args);
            } catch (InvocationTargetException e) {
                throw e.getTargetException();
            } finally {
                if (method.getName().equals("close") && released.compareAndSet(false, true)) {
                    permits.release();
                }
            }
        });
    }
}
