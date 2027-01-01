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
 *
 * <p>Changes are committed when a method returns, unless the store takes part in a transaction of the caller (see the
 * readme of {@code nostr-store}): then they are kept if that is committed.
 */
public interface EventStore extends AutoCloseable {

    /**
     * Stores the event.
     *
     * @return what happened to the event: {@link IngestResult.Status#FAILED} if storing it failed
     * @throws StoreException if the store cannot write at all
     */
    default IngestResult ingest(Event event) {
        return ingest(event, null);
    }

    /**
     * Stores the event and records the relay it has been seen on.
     *
     * @param relayUrl the relay the event came from, or {@code null}
     * @throws IllegalArgumentException if the url is not a websocket url
     */
    default IngestResult ingest(Event event, String relayUrl) {
        return ingestAll(List.of(event), relayUrl).getFirst();
    }

    /**
     * Whether a request to vanish (NIP-62) deletes the author's events; if not, it is stored as an ordinary event.
     * The relays a request is addressed to are not checked.
     */
    boolean appliesVanish();

    /**
     * Whether a request to vanish of the author has been applied: {@code false} if the store does not apply them.
     */
    boolean isVanished(byte[] pubkey);

    /**
     * Stores the events together. An event that cannot be stored does not affect the others.
     */
    default List<IngestResult> ingestAll(List<Event> events) {
        return ingestAll(events, null);
    }

    /**
     * Same as {@link #ingestAll(List)}, recording the relay the events have been seen on.
     *
     * @param relayUrl the relay the events came from, or {@code null}
     * @throws IllegalArgumentException if the url is not a websocket url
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
     *
     * @throws org.tbk.nostr.store.codec.InvalidEventException if the event is malformed
     */
    boolean isDeleted(Event event);

    /**
     * Deletes the events with the given ids (and their index entries), whoever asks.
     *
     * @return the number of deleted events
     */
    int deleteByIds(Collection<byte[]> ids);

    /**
     * Returns the relays the event has been seen on.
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
     * Adds a listener for stored events. It is called after the commit.
     */
    void addListener(StoreListener listener);

    void removeListener(StoreListener listener);

    @Override
    void close();
}
