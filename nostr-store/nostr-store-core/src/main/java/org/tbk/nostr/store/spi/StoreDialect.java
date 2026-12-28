package org.tbk.nostr.store.spi;

import org.tbk.nostr.store.StoredEvent;

import java.util.List;

/**
 * What differs between the engines: how a set of ranges is executed, batched statements and locking.
 * Everything else is shared SQL.
 */
public interface StoreDialect {

    /**
     * Serialises the writes of the given authors until the end of the transaction. A no-op with a single writer.
     *
     * @param pubkeys distinct, sorted
     */
    void lockAuthors(StoreConnection connection, List<byte[]> pubkeys);

    /**
     * Returns the newest events of the ranges: at most {@code limit}, distinct, newest first, not expired.
     */
    List<StoredEvent> selectRanges(StoreConnection connection, RangeQuery query);

    /**
     * Returns the events with the given ids, in no particular order.
     */
    List<StoredEvent> selectByIds(StoreConnection connection, List<byte[]> ids);

    /**
     * Returns a range for every kind that exists under each key (a loose index scan).
     *
     * @param deadlineNanos the {@link System#nanoTime()} at which to give up
     */
    List<Range> enumerateKinds(StoreConnection connection, RangeQuery.Driver driver, List<byte[]> keys, long deadlineNanos);

    /**
     * Counts the index entries of the ranges that are not expired.
     */
    long countRanges(StoreConnection connection, RangeQuery query);

    /**
     * @param expiresAt when the event of the entries expires, or {@code null}: range reads skip expired entries
     */
    void insertTags(StoreConnection connection, List<byte[]> tagKeys, int kind, long createdAt, long seq, Long expiresAt);

    void deleteTags(StoreConnection connection, List<byte[]> tagKeys, int kind, long createdAt, long seq);

    /**
     * Deletes the relays the events were seen on.
     */
    void deleteSeenOn(StoreConnection connection, long[] seqs);
}
