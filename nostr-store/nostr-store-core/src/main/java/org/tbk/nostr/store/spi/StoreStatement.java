package org.tbk.nostr.store.spi;

import java.util.List;

/**
 * A prepared statement. Parameters and columns are numbered from one.
 *
 * <p>Statements are owned by their connection and reused: call {@link #reset()} when done with a result.
 */
public interface StoreStatement {

    StoreStatement bindLong(int index, long value);

    StoreStatement bindBytes(int index, byte[] value);

    StoreStatement bindText(int index, String value);

    StoreStatement bindNull(int index);

    /**
     * Binds an array of byte strings. Optional: only engines whose dialect uses arrays support it.
     */
    default StoreStatement bindBytesArray(int index, List<byte[]> values) {
        throw new UnsupportedOperationException("Arrays are not supported");
    }

    /**
     * Binds an array of integers. Optional, see {@link #bindBytesArray(int, List)}.
     */
    default StoreStatement bindLongArray(int index, long[] values) {
        throw new UnsupportedOperationException("Arrays are not supported");
    }

    /**
     * Executes the statement on the first call and moves to the next row.
     *
     * @return {@code false} if there are no more rows
     */
    boolean step();

    long getLong(int column);

    byte[] getBytes(int column);

    String getText(int column);

    boolean isNull(int column);

    /**
     * Executes a statement that returns no rows.
     *
     * @return the number of affected rows
     */
    int execute();

    /**
     * Closes the current result, if any. The statement can be bound and executed again.
     */
    void reset();
}
