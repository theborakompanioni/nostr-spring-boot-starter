package org.tbk.nostr.example.relay.impl;

import fr.acinq.bitcoin.XonlyPublicKey;
import lombok.NonNull;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.UncategorizedDataAccessException;
import org.springframework.data.jpa.domain.Specification;
import org.sqlite.SQLiteException;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.base.EventUri;
import org.tbk.nostr.base.IndexedTag;
import org.tbk.nostr.base.Kinds;
import org.tbk.nostr.example.relay.domain.event.EventEntity;
import org.tbk.nostr.example.relay.domain.event.EventEntityService;
import org.tbk.nostr.example.relay.domain.event.EventEntitySpecifications;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.relay.NostrSupport;
import org.tbk.nostr.relay.nip1.Nip1Support;
import org.tbk.nostr.relay.nip40.Nip40Support;
import org.tbk.nostr.relay.nip9.Nip9Support;
import org.tbk.nostr.util.MoreTags;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.sql.SQLException;
import java.time.Instant;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;

import static java.util.Objects.requireNonNull;

public class NostrSupportService implements NostrSupport, Nip1Support, Nip9Support, Nip40Support {

    static final int FETCH_BATCH_SIZE = 100;

    // SQL standard: "integrity constraint violation - unique violation" (e.g. postgres)
    private static final String UNIQUE_VIOLATION_SQL_STATE = "23505";

    private final EventEntityService eventEntityService;

    public NostrSupportService(EventEntityService eventEntityService) {
        this.eventEntityService = requireNonNull(eventEntityService);
    }

    @Override
    public Mono<OkResponse> createEvent(Event event) {
        return Mono.fromCallable(() -> {
            OkResponse.Builder okBuilder = OkResponse.newBuilder()
                    .setEventId(event.getId())
                    .setSuccess(false);

            try {
                EventEntity eventEntity = eventEntityService.createEvent(event);
                okBuilder.setSuccess(eventEntity != null);
            } catch (Exception e) {
                okBuilder.mergeFrom(handleEventMessageException(e, okBuilder).buildPartial());
            }

            return okBuilder.build();
        });
    }

    private static OkResponse.Builder handleEventMessageException(Exception e, OkResponse.Builder okBuilder) {
        if (e instanceof UncategorizedDataAccessException udae) {
            Throwable mostSpecificCause = udae.getMostSpecificCause();
            if (mostSpecificCause instanceof SQLiteException sqliteException) {
                switch (sqliteException.getResultCode()) {
                    case SQLITE_CONSTRAINT_UNIQUE, SQLITE_CONSTRAINT_PRIMARYKEY ->
                            okBuilder.setSuccess(true).setMessage("duplicate: Already have this event.");
                    case SQLITE_CONSTRAINT_CHECK -> okBuilder.setMessage("error: %s".formatted("Check failed."));
                    default ->
                            okBuilder.setMessage("error: %s".formatted("Storage error (%d).".formatted(sqliteException.getResultCode().code)));
                }
            } else {
                okBuilder.setMessage("error: %s".formatted("Undefined storage error."));
            }
        } else if (e instanceof DataIntegrityViolationException && isUniqueViolation(e)) {
            okBuilder.setSuccess(true).setMessage("duplicate: Already have this event.");
        } else if (e instanceof DataIntegrityViolationException) {
            // e.g. values that cannot be stored (like strings containing NUL characters in postgres)
            okBuilder.setMessage("error: %s".formatted("Storage error."));
        } else {
            okBuilder.setMessage("error: %s".formatted("Unknown reason."));
        }

        return okBuilder;
    }

    /**
     * Returns whether the given exception has been caused by a unique constraint violation (i.e. the event is already
     * stored): other integrity violations (e.g. invalid values) must not be acknowledged as duplicates.
     */
    private static boolean isUniqueViolation(Throwable e) {
        if (e instanceof DuplicateKeyException) {
            return true;
        }
        for (Throwable it = e; it != null; it = it.getCause() == it ? null : it.getCause()) {
            if (it instanceof SQLException sqlException && UNIQUE_VIOLATION_SQL_STATE.equals(sqlException.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Small results are fetched at once. Large results (e.g. many filters with high limits) are fetched in batches:
     * first only the ids of the matching events, then the events themselves - batch by batch, as they are consumed.
     * This bounds the number of events held in memory at the same time.
     */
    @Override
    public Flux<Event> findAll(Collection<Filter> filters) {
        return Flux.defer(() -> {
            if (eventEntityService.maxResultCount(filters) <= FETCH_BATCH_SIZE) {
                return Flux.fromIterable(eventEntityService.findAll(filters));
            }
            return Flux.fromIterable(eventEntityService.findAllIds(filters))
                    .buffer(FETCH_BATCH_SIZE)
                    .concatMapIterable(eventEntityService::findAllByIds, 1);
        }).map(EventEntity::toNostrEvent);
    }

    @Override
    public Flux<Event> findAllAfterCreatedAtInclusive(XonlyPublicKey author, int kind, Instant createdAt) {
        return Flux.defer(() -> {
            Specification<EventEntity> specs = allAfterCreatedAtInclusiveSpec(author, kind, createdAt);

            return Flux.fromIterable(eventEntityService.findAll(specs));
        }).map(EventEntity::toNostrEvent);
    }

    @Override
    public Flux<Event> findAllAfterCreatedAtInclusiveWithTag(XonlyPublicKey author, int kind, Instant createdAt, IndexedTag tagName, String firstTagValue) {
        return Flux.defer(() -> {
            Specification<EventEntity> specs = allAfterCreatedAtInclusiveSpec(author, kind, createdAt)
                    .and(EventEntitySpecifications.hasTagWithFirstValue(tagName, firstTagValue));

            return Flux.fromIterable(eventEntityService.findAll(specs));
        }).map(EventEntity::toNostrEvent);
    }

    @Override
    public Mono<Void> deleteAllBeforeCreatedAtInclusive(XonlyPublicKey publicKey, int kind, Instant createdAt) {
        return Mono.fromRunnable(() -> {
            eventEntityService.markDeleted(publicKey, allBeforeCreatedAtInclusive(publicKey, kind, createdAt));
        });
    }

    @Override
    public Mono<Void> deleteAllBeforeCreatedAtInclusiveWithTag(XonlyPublicKey publicKey, int kind, Instant createdAt, IndexedTag tagName, String firstTagValue) {
        return Mono.fromRunnable(() -> {
            eventEntityService.markDeleted(publicKey, allBeforeCreatedAtInclusive(publicKey, kind, createdAt)
                    .and(EventEntitySpecifications.hasTagWithFirstValue(tagName, firstTagValue)));
        });
    }

    @Override
    public Mono<Void> markExpiresAt(EventId eventId, Instant expiresAt) {
        // nothing to do: the expiration is stored together with the event (atomically) when it is created,
        // see {@link EventEntity} - another update would just write the same value again.
        return Mono.empty();
    }

    @Override
    public Mono<Void> deleteAllByEventIds(XonlyPublicKey author, Collection<EventId> deletableEventIds) {
        return Mono.fromRunnable(() -> {
            eventEntityService.markDeletedByEventIds(author, deletableEventIds);
        });
    }

    @Override
    public Mono<Void> deleteAllByEventUris(XonlyPublicKey author, Collection<EventUri> deletableEventUris, Instant createdBeforeInclusive) {
        return Mono.fromRunnable(() -> {
            eventEntityService.markDeletedByEventUris(author, deletableEventUris, createdBeforeInclusive);
        });
    }

    /**
     * Checks for deletion events referencing the given event by its id ("e" tag) or - for replaceable and addressable
     * events - by its coordinates ("a" tag), if the deletion event is not older than the event (NIP-09).
     *
     * <p>Without the latter, an event deleted via its coordinates could be published again after it has been purged.
     */
    @Override
    public Mono<Boolean> hasDeletionEvent(XonlyPublicKey author, Event event) {
        return Mono.fromCallable(() -> {
            Specification<EventEntity> deletionEventsOfAuthor = EventEntitySpecifications.hasPubkey(author)
                    .and(EventEntitySpecifications.hasKind(Kinds.kindDeletion));

            Specification<EventEntity> referencingId = EventEntitySpecifications.hasTagWithFirstValue(IndexedTag.e, EventId.of(event).toHex());

            List<String> coordinates = coordinates(event);
            Specification<EventEntity> referencing = coordinates.isEmpty() ? referencingId : Specification.anyOf(
                    referencingId,
                    Specification.anyOf(coordinates.stream()
                                    .map(it -> EventEntitySpecifications.hasTagWithFirstValue(IndexedTag.a, it))
                                    .toList())
                            .and(EventEntitySpecifications.isCreatedAfterInclusive(Instant.ofEpochSecond(event.getCreatedAt())))
            );

            return eventEntityService.exists(deletionEventsOfAuthor.and(referencing));
        });
    }

    /**
     * Returns the possible values of "a" tags referencing the given event: "<kind>:<pubkey>:<d-tag>" for addressable
     * events and "<kind>:<pubkey>" (or "<kind>:<pubkey>:") for replaceable events.
     */
    static List<String> coordinates(Event event) {
        String prefix = "%d:%s".formatted(event.getKind(), HexFormat.of().formatHex(event.getPubkey().toByteArray()));
        if (Nip1.isAddressableEvent(event)) {
            String identifier = MoreTags.findByName(event, IndexedTag.d).stream()
                    .findFirst()
                    .filter(it -> it.getValuesCount() > 0)
                    .map(it -> it.getValues(0))
                    .orElse("");
            return List.of(prefix + ":" + identifier);
        }
        if (Nip1.isReplaceableEvent(event)) {
            return List.of(prefix, prefix + ":");
        }
        return List.of();
    }

    @NonNull
    private static Specification<EventEntity> allAfterCreatedAtInclusiveSpec(XonlyPublicKey author, int kind, Instant createdAt) {
        return EventEntitySpecifications.hasPubkey(author)
                .and(EventEntitySpecifications.hasKind(kind))
                .and(EventEntitySpecifications.isCreatedAfterInclusive(createdAt))
                .and(EventEntitySpecifications.isNotDeleted())
                .and(EventEntitySpecifications.isNotExpired());
    }

    @NonNull
    private static Specification<EventEntity> allBeforeCreatedAtInclusive(XonlyPublicKey publicKey, int kind, Instant createdAt) {
        return EventEntitySpecifications.hasPubkey(publicKey)
                .and(EventEntitySpecifications.hasKind(kind))
                .and(EventEntitySpecifications.isCreatedBeforeInclusive(createdAt))
                .and(EventEntitySpecifications.isNotDeleted());
    }
}
