package org.tbk.nostr.store.spi;

import java.util.function.Function;

/**
 * Hands out connections. The implementation decides how reads and writes are scheduled, e.g. a single writer
 * with group commits on SQLite.
 */
public interface ConnectionSource extends AutoCloseable {

    /**
     * Runs the work on a connection for reading, outside a transaction.
     */
    <T> T read(Function<StoreConnection, T> work);

    /**
     * Runs the work in a write transaction and returns after it has been committed. If the work throws, its changes
     * are rolled back.
     */
    <T> T write(Function<StoreConnection, T> work);

    /**
     * Runs the action once the last write of the calling thread is committed: at once, unless the write is part of a
     * transaction of the caller. Never, if that is rolled back.
     */
    default void afterCommit(Runnable action) {
        action.run();
    }

    @Override
    void close();
}
