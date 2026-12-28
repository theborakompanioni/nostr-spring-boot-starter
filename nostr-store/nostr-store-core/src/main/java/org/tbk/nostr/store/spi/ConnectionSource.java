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

    @Override
    void close();
}
