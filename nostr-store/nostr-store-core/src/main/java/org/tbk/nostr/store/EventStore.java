package org.tbk.nostr.store;

import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * Stores Nostr events and answers NIP-01 filters.
 *
 * <p>Events must be verified (id and signature) before they are passed to the store.
 */
public interface EventStore extends AutoCloseable {

    IngestResult ingest(Event event);

    /**
     * Stores the event and records the relay it has been seen on (client mode only).
     *
     * @param relayUrl the relay the event came from
     */
    IngestResult ingest(Event event, String relayUrl);

    /**
     * Stores the events in one transaction. An event that cannot be stored does not affect the others.
     */
    List<IngestResult> ingestAll(List<Event> events);

    /**
     * Same as {@link #ingestAll(List)}, recording the relay the events have been seen on (client mode only).
     */
    List<IngestResult> ingestAll(List<Event> events, String relayUrl);

    /**
     * Returns the events matching any of the filters, newest first (lowest id first on equal timestamps).
     *
     * @throws UnsupportedFilterException if a filter is refused
     */
    List<StoredEvent> query(Collection<Filter> filters);

    default List<StoredEvent> query(Filter filter) {
        return query(List.of(filter));
    }

    /**
     * Counts the events matching any of the filters (NIP-45), ignoring their limits.
     */
    CountResult count(Collection<Filter> filters);

    Optional<StoredEvent> findById(byte[] id);

    /**
     * Returns the current version of a replaceable or addressable event.
     *
     * @param identifier the value of the {@code d} tag, ignored for replaceable kinds
     */
    Optional<StoredEvent> findByAddress(byte[] pubkey, int kind, String identifier);

    /**
     * Returns whether the event would be refused because of a deletion request (NIP-09).
     */
    boolean isDeleted(Event event);

    /**
     * Deletes the events with the given ids (and their index entries), whoever asks.
     *
     * @return the number of deleted events
     */
    int deleteByIds(Collection<byte[]> ids);

    /**
     * Returns the relays the event has been seen on (client mode only).
     */
    List<String> findRelays(byte[] id);

    /**
     * Deletes at most {@code limit} expired events (NIP-40).
     *
     * @return the number of deleted events
     */
    int purgeExpired(int limit);

    /**
     * Deletes at most {@code limit} events that expired at or before the given time.
     *
     * @return the number of deleted events
     */
    int purgeExpired(long expiredBefore, int limit);

    /**
     * Deletes at most {@code limit} events created before the given time, oldest first. Deletion requests (kind 5)
     * are kept, as they prevent deleted events from being stored again.
     *
     * @return the number of deleted events
     */
    int deleteCreatedBefore(long createdAt, int limit);

    /**
     * Continues deleting the events of vanished pubkeys (NIP-62), e.g. after a restart.
     *
     * @return the number of deleted events
     */
    int continueVanish(int limit);

    /**
     * Removes at most {@code limit} index entries of events that do not exist anymore.
     *
     * @return the number of removed entries
     */
    int removeOrphanTagRows(int limit);

    /**
     * Rebuilds the tag index and the address keys from the stored tags.
     *
     * @return the number of events processed
     */
    long rebuildTagIndex();

    void addListener(StoreListener listener);

    void removeListener(StoreListener listener);

    @Override
    void close();
}
