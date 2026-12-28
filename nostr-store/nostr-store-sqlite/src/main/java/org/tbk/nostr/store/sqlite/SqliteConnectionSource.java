package org.tbk.nostr.store.sqlite;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tbk.nostr.store.StoreException;
import org.tbk.nostr.store.jdbc.JdbcAutoCommit;
import org.tbk.nostr.store.jdbc.JdbcConnections;
import org.tbk.nostr.store.spi.ConnectionSource;
import org.tbk.nostr.store.spi.StoreConnection;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/**
 * SQLite allows one writer at a time: all writes go through a queue to a single thread, which commits them in
 * groups. Each write runs in a savepoint, so one failure does not void the others of its group.
 *
 * <p>Reads use a separate pool, if there is one. Otherwise (in-memory databases) they use the writer, too.
 */
public final class SqliteConnectionSource implements ConnectionSource {
    private static final Logger log = LoggerFactory.getLogger(SqliteConnectionSource.class);

    private static final String SAVEPOINT = "SAVEPOINT nostr_write";
    private static final String RELEASE = "RELEASE SAVEPOINT nostr_write";
    private static final String ROLLBACK_TO = "ROLLBACK TO SAVEPOINT nostr_write";

    private final DataSource writer;
    private final DataSource reader;
    private final int maxGroupSize;
    private final Runnable onClose;
    private final JdbcConnections connections = new JdbcConnections(0);
    private final BlockingQueue<Write<?>> queue = new LinkedBlockingQueue<>();
    private final Thread thread;
    private volatile boolean closed;

    /**
     * @param writer       a pool of a single connection
     * @param reader       a pool of read-only connections, or {@code null} to read through the writer
     * @param maxGroupSize the maximum number of writes per commit
     * @param onClose      run after the writer has stopped, e.g. to close the pools
     */
    public SqliteConnectionSource(DataSource writer, DataSource reader, int maxGroupSize, Runnable onClose) {
        if (maxGroupSize <= 0) {
            throw new IllegalArgumentException("'maxGroupSize' must be greater than zero");
        }
        this.writer = writer;
        this.reader = reader;
        this.maxGroupSize = maxGroupSize;
        this.onClose = onClose;
        this.thread = new Thread(this::run, "nostr-store-sqlite-writer");
        this.thread.setDaemon(true);
        this.thread.start();
    }

    private static final class Write<T> {
        private final Function<StoreConnection, T> work;
        private final boolean transactional;
        private final CompletableFuture<T> future = new CompletableFuture<>();
        private T result;
        private Throwable failure;

        Write(Function<StoreConnection, T> work, boolean transactional) {
            this.work = work;
            this.transactional = transactional;
        }

        void run(StoreConnection connection) {
            result = work.apply(connection);
        }

        void complete(Throwable groupFailure) {
            if (failure != null) {
                future.completeExceptionally(failure);
            } else if (groupFailure != null) {
                future.completeExceptionally(groupFailure);
            } else {
                future.complete(result);
            }
        }
    }

    @Override
    public <T> T read(Function<StoreConnection, T> work) {
        if (reader == null) {
            return submit(new Write<>(work, false));
        }
        try (Connection connection = reader.getConnection(); JdbcAutoCommit ignored = JdbcAutoCommit.on(connection)) {
            return work.apply(connections.of(connection));
        } catch (SQLException e) {
            throw new StoreException("Could not read: " + e.getMessage(), e);
        }
    }

    @Override
    public <T> T write(Function<StoreConnection, T> work) {
        return submit(new Write<>(work, true));
    }

    private <T> T submit(Write<T> write) {
        if (closed) {
            throw new StoreException("Store is closed");
        }
        if (Thread.currentThread() == thread) {
            throw new IllegalStateException("Nested writes are not supported");
        }
        queue.add(write);
        // closed in the meantime: the writer may be gone, and the queue emptied
        if (closed && queue.remove(write)) {
            throw new StoreException("Store is closed");
        }
        try {
            return write.future.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new StoreException("Interrupted while waiting for the writer", e);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw new StoreException("Write failed: " + e.getCause().getMessage(), e.getCause());
        }
    }

    private void run() {
        List<Write<?>> group = new ArrayList<>(maxGroupSize);
        while (true) {
            group.clear();
            try {
                Write<?> first = queue.poll(100, TimeUnit.MILLISECONDS);
                if (first == null) {
                    if (closed) {
                        return;
                    }
                    continue;
                }
                group.add(first);
                queue.drainTo(group, maxGroupSize - 1);
            } catch (InterruptedException e) {
                return;
            }
            commit(group);
        }
    }

    private void commit(List<Write<?>> group) {
        Throwable groupFailure = null;
        // the transaction is begun and ended here, not by the driver
        try (Connection pooled = writer.getConnection(); JdbcAutoCommit ignored = JdbcAutoCommit.on(pooled)) {
            StoreConnection connection = connections.of(pooled);
            connection.execute("BEGIN IMMEDIATE");
            try {
                for (Write<?> write : group) {
                    boolean savepoint = write.transactional && group.size() > 1;
                    if (savepoint) {
                        connection.execute(SAVEPOINT);
                    }
                    try {
                        write.run(connection);
                        if (savepoint) {
                            connection.execute(RELEASE);
                        }
                    } catch (RuntimeException | Error e) {
                        write.failure = e;
                        if (savepoint) {
                            connection.execute(ROLLBACK_TO);
                            connection.execute(RELEASE);
                        } else if (write.transactional) {
                            // the only write of its group: nothing else to keep
                            throw e;
                        }
                    }
                }
                connection.execute("COMMIT");
            } catch (RuntimeException | Error e) {
                groupFailure = e;
                try {
                    connection.execute("ROLLBACK");
                } catch (RuntimeException rollbackFailure) {
                    log.warn("Could not roll back: {}", rollbackFailure.getMessage());
                }
            }
        } catch (SQLException | RuntimeException e) {
            groupFailure = e instanceof RuntimeException ? e : new StoreException("Could not write: " + e.getMessage(), e);
        }
        // never before the commit
        for (Write<?> write : group) {
            write.complete(groupFailure);
        }
    }

    @Override
    public void close() {
        closed = true;
        try {
            thread.join(TimeUnit.SECONDS.toMillis(30));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        StoreException closedFailure = new StoreException("Store is closed");
        for (Write<?> write = queue.poll(); write != null; write = queue.poll()) {
            write.future.completeExceptionally(closedFailure);
        }
        onClose.run();
    }
}
