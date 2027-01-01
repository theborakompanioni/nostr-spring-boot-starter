package org.tbk.nostr.store.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.tbk.nostr.store.StoreException;
import org.tbk.nostr.store.jdbc.JdbcAutoCommit;
import org.tbk.nostr.store.jdbc.JdbcConnections;
import org.tbk.nostr.store.spi.ConnectionSource;
import org.tbk.nostr.store.spi.StoreConnection;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Takes part in the transaction of the calling thread, if there is one on the same datasource: changes are kept if it
 * commits, and passed on after that. Otherwise, the store's own connections are used.
 *
 * <p>Within a transaction, each call runs in a savepoint: its failure does not void the transaction.
 */
final class TransactionalConnectionSource implements ConnectionSource {
    private static final Logger log = LoggerFactory.getLogger(TransactionalConnectionSource.class);

    private static final String SAVEPOINT = "SAVEPOINT nostr_joined";
    private static final String RELEASE = "RELEASE SAVEPOINT nostr_joined";
    private static final String ROLLBACK_TO = "ROLLBACK TO SAVEPOINT nostr_joined";

    private final ConnectionSource target;
    private final DataSource dataSource;
    private final Engine engine;
    private final JdbcConnections connections;

    /**
     * @param begin     begins a transaction that writes
     * @param writeLock run before the first read of a write within a transaction of the application, or {@code null}
     */
    record Engine(String begin, String writeLock) {
        static final Engine POSTGRES = new Engine("BEGIN", null);
        // a transaction that reads first cannot write anymore if somebody else wrote in between
        static final Engine SQLITE = new Engine("BEGIN IMMEDIATE", "DELETE FROM nostr_store_event WHERE 0");
    }

    /**
     * @param target     used outside of transactions
     * @param dataSource the datasource of the application, as used by its transaction manager
     */
    TransactionalConnectionSource(ConnectionSource target, DataSource dataSource, Engine engine, int queryTimeoutSeconds) {
        this.target = target;
        this.dataSource = dataSource;
        this.engine = engine;
        this.connections = new JdbcConnections(queryTimeoutSeconds);
    }

    private interface BoundWork<T> {
        T run(Connection connection) throws SQLException;
    }

    // the calling thread holds a connection of the datasource already: waiting for another one might never end
    private <T> T onBoundConnection(BoundWork<T> work) {
        Connection connection = DataSourceUtils.getConnection(dataSource);
        try {
            return work.run(connection);
        } catch (SQLException e) {
            throw new StoreException("Could not access the database: " + e.getMessage(), e);
        } finally {
            DataSourceUtils.releaseConnection(connection, dataSource);
        }
    }

    private boolean isBound() {
        return TransactionSynchronizationManager.hasResource(dataSource);
    }

    private static boolean isTransactional(Connection connection) throws SQLException {
        if (connection.getAutoCommit()) {
            return false;
        }
        // synchronizations are gone when a transaction has been completed, but its connection is still bound
        return TransactionSynchronizationManager.isSynchronizationActive() == TransactionSynchronizationManager.isActualTransactionActive();
    }

    @Override
    public <T> T read(Function<StoreConnection, T> work) {
        if (!isBound()) {
            return target.read(work);
        }
        return onBoundConnection(connection -> {
            if (isTransactional(connection)) {
                joinIfSynchronized();
                return inSavepoint(connections.of(connection), work);
            }
            try (JdbcAutoCommit ignored = JdbcAutoCommit.on(connection)) {
                return work.apply(connections.of(connection));
            }
        });
    }

    @Override
    public <T> T write(Function<StoreConnection, T> work) {
        if (!isBound()) {
            return target.write(work);
        }
        return onBoundConnection(connection -> {
            if (isTransactional(connection)) {
                joinIfSynchronized();
                return inSavepoint(connections.of(connection), c -> {
                    if (engine.writeLock() != null) {
                        c.execute(engine.writeLock());
                    }
                    return work.apply(c);
                });
            }
            try (JdbcAutoCommit ignored = JdbcAutoCommit.on(connection)) {
                return inTransaction(connections.of(connection), work);
            }
        });
    }

    private <T> T inSavepoint(StoreConnection connection, Function<StoreConnection, T> work) {
        connection.execute(SAVEPOINT);
        try {
            T result = work.apply(connection);
            connection.execute(RELEASE);
            return result;
        } catch (RuntimeException | Error e) {
            try {
                connection.execute(ROLLBACK_TO);
                connection.execute(RELEASE);
            } catch (RuntimeException rollbackFailure) {
                e.addSuppressed(rollbackFailure);
                // what is left of the transaction is not what its owner believes
                if (TransactionSynchronizationManager.getResource(dataSource) instanceof ConnectionHolder holder) {
                    holder.setRollbackOnly();
                }
            }
            throw e;
        }
    }

    private <T> T inTransaction(StoreConnection connection, Function<StoreConnection, T> work) {
        connection.execute(engine.begin());
        try {
            T result = work.apply(connection);
            connection.execute("COMMIT");
            return result;
        } catch (RuntimeException | Error e) {
            try {
                connection.execute("ROLLBACK");
            } catch (RuntimeException rollbackFailure) {
                e.addSuppressed(rollbackFailure);
            }
            throw e;
        }
    }

    @Override
    public void afterCommit(Runnable action) {
        boolean deferred = isBound() && TransactionSynchronizationManager.isSynchronizationActive()
                           && onBoundConnection(TransactionalConnectionSource::isTransactional);
        if (deferred) {
            joined().actions.add(action);
        } else {
            target.afterCommit(action);
        }
    }

    private void joinIfSynchronized() {
        // `usedAfterCommit` is reset before the commit
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            joined().usedAfterCommit = true;
        }
    }

    private Joined joined() {
        for (TransactionSynchronization it : TransactionSynchronizationManager.getSynchronizations()) {
            if (it instanceof Joined joined && joined.owner() == this) {
                return joined;
            }
        }
        Joined joined = new Joined();
        TransactionSynchronizationManager.registerSynchronization(joined);
        return joined;
    }

    /**
     * What to do after the transaction of the application.
     */
    private final class Joined implements TransactionSynchronization {
        private final List<Runnable> actions = new ArrayList<>();
        private final Map<Object, Integer> savepoints = new IdentityHashMap<>();
        // zero if this is registered after the commit
        private int actionsBeforeCommit;
        private boolean usedAfterCommit;

        private TransactionalConnectionSource owner() {
            return TransactionalConnectionSource.this;
        }

        @Override
        public void savepoint(Object savepoint) {
            savepoints.put(savepoint, actions.size());
        }

        @Override
        public void savepointRollback(Object savepoint) {
            // an unknown savepoint is older than the first change
            int kept = savepoints.getOrDefault(savepoint, 0);
            while (actions.size() > kept) {
                actions.removeLast();
            }
        }

        @Override
        public void beforeCompletion() {
            actionsBeforeCommit = actions.size();
            usedAfterCommit = false;
        }

        @Override
        public void afterCompletion(int status) {
            if (status != STATUS_COMMITTED) {
                return;
            }
            List<Runnable> committed = actions;
            // by other synchronizations: nobody else would end the transaction that began with it
            if (usedAfterCommit && isBound()) {
                try {
                    onBoundConnection(connection -> {
                        if (!connection.getAutoCommit()) {
                            connection.commit();
                        }
                        return null;
                    });
                } catch (RuntimeException e) {
                    log.error("Could not save changes made after the commit of a transaction", e);
                    committed = actions.subList(0, actionsBeforeCommit);
                }
            }
            committed.forEach(Runnable::run);
        }
    }

    @Override
    public void close() {
        target.close();
    }
}
