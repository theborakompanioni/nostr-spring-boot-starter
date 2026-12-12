package org.tbk.nostr.example.relay.domain.event;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.transaction.annotation.Transactional;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.base.EventUri;
import org.tbk.nostr.base.Kinds;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

// also applies to the default methods: they call other methods on `this`, i.e. bypass the transactional proxy.
// Read-only transactions use the reader pool on sqlite (see SqliteDataSourceConfig).
@Transactional
public interface EventEntityService {

    EventEntity createEvent(Event event);

    @Transactional(readOnly = true)
    default Optional<EventEntity> findById(EventId eventId) {
        return findById(EventEntity.EventEntityId.of(eventId.toHex()));
    }

    Optional<EventEntity> findById(EventEntity.EventEntityId eventId);

    List<EventEntity> findAll(Collection<Filter> filters);

    /**
     * Returns the ids of the events {@link #findAll(Collection)} would return (in the same order), without loading
     * the events themselves. Use with {@link #findAllByIds(List)} to load large results in batches.
     */
    List<EventEntity.EventEntityId> findAllIds(Collection<Filter> filters);

    /**
     * Returns the events with the given ids in the order of the given ids (unknown ids are skipped).
     */
    List<EventEntity> findAllByIds(List<EventEntity.EventEntityId> ids);

    /**
     * Returns the maximum number of events {@link #findAll(Collection)} can return for the given filters.
     */
    long maxResultCount(Collection<Filter> filters);

    /**
     * Returns all events matching the given specification. Only use with specifications that are known
     * to match a small number of events (e.g. replaceable events of a single author and kind).
     */
    List<EventEntity> findAll(Specification<EventEntity> specs);

    boolean exists(Specification<EventEntity> specs);

    default List<EventId> markDeleted(XonlyPublicKey author, EventId deletableEventId) {
        return markDeletedByEventIds(author, List.of(deletableEventId));
    }

    default List<EventId> markDeleted(XonlyPublicKey author, EventUri deletableEventUri, Instant createdBeforeInclusive) {
        return markDeletedByEventUris(author, List.of(deletableEventUri), createdBeforeInclusive);
    }

    default List<EventId> markDeletedByEventIds(XonlyPublicKey author, Collection<EventId> deletableEventIds) {
        if (deletableEventIds.isEmpty()) {
            // must return early: an empty `anyOf` specification would match all events of the author
            return List.of();
        }
        // NIP-09: "Publishing a deletion request event against a deletion request has no effect."
        return markDeleted(author, Specification.anyOf(deletableEventIds.stream()
                        .map(EventEntitySpecifications::hasId)
                        .collect(Collectors.toList()))
                .and(Specification.not(EventEntitySpecifications.hasKind(Kinds.kindDeletion))));
    }

    /**
     * Marks all versions of the events referenced by the given coordinates as deleted, that have been created before
     * (or at) the given instant (NIP-09).
     */
    default List<EventId> markDeletedByEventUris(XonlyPublicKey author, Collection<EventUri> deletableEventUris, Instant createdBeforeInclusive) {
        if (deletableEventUris.isEmpty()) {
            // must return early: an empty `anyOf` specification would match all events of the author
            return List.of();
        }
        return markDeleted(author, Specification.anyOf(deletableEventUris.stream()
                        .map(EventEntitySpecifications::matches)
                        .collect(Collectors.toList()))
                .and(EventEntitySpecifications.isCreatedBeforeInclusive(createdBeforeInclusive)));
    }

    List<EventId> markDeleted(XonlyPublicKey author, Specification<EventEntity> specs);

    void markExpiresAt(EventId eventId, Instant expiresAt);

    /**
     * Purges (at most {@code limit}) events that have been marked as deleted before {@code deletedBefore} or that
     * expired before {@code expiredBefore}: their content and tags are removed permanently.
     *
     * <p>A tombstone of each event (id, pubkey, kind, timestamps and signature) is kept: it prevents the same event from
     * being accepted (and served) again, e.g. older versions of replaceable events or events deleted via NIP-09.
     * Deletion events (kind 5) are never purged, as they prevent deleted events from being accepted again.
     *
     * @return the number of purged events
     */
    int purge(Instant deletedBefore, Instant expiredBefore, int limit);
}
