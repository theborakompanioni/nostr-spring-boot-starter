package org.tbk.nostr.example.relay.impl;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.base.EventUri;
import org.tbk.nostr.base.IndexedTag;
import org.tbk.nostr.base.Kinds;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.relay.NostrSupport;
import org.tbk.nostr.relay.nip1.Nip1Support;
import org.tbk.nostr.relay.nip40.Nip40Support;
import org.tbk.nostr.relay.nip9.Nip9Support;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.IngestResult;
import org.tbk.nostr.store.StoredEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import javax.annotation.Nullable;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import static java.util.Objects.requireNonNull;

/**
 * Stores and reads events through the {@link EventStore}.
 *
 * <p>The store applies the rules of replaceable events, deletion requests and expirations when an event is stored:
 * the deletes asked for by the relay's interceptors find nothing left to do.
 */
public class NostrSupportService implements NostrSupport, Nip1Support, Nip9Support, Nip40Support {

    private final EventStore store;

    public NostrSupportService(EventStore store) {
        this.store = requireNonNull(store);
    }

    @Override
    public Mono<OkResponse> createEvent(Event event) {
        return Mono.fromCallable(() -> toOkResponse(event, store.ingest(event)));
    }

    static OkResponse toOkResponse(Event event, IngestResult result) {
        OkResponse.Builder ok = OkResponse.newBuilder().setEventId(event.getId());
        return (switch (result.status()) {
            case STORED, EPHEMERAL -> ok.setSuccess(true);
            case DUPLICATE -> ok.setSuccess(true).setMessage("duplicate: Already have this event.");
            case OUTDATED -> ok.setSuccess(true).setMessage("duplicate: A newer version of this event already exists.");
            case OUTDATED_LOWER_ID -> ok.setSuccess(true)
                    .setMessage("duplicate: A version of this event with the same timestamp and a lower id already exists.");
            case DELETED -> ok.setSuccess(false).setMessage("blocked: This event has been deleted.");
            case VANISHED -> ok.setSuccess(false).setMessage("blocked: The author asked to be forgotten.");
            case EXPIRED -> ok.setSuccess(false).setMessage("invalid: Event is expired.");
            case INVALID -> ok.setSuccess(false).setMessage("invalid: %s".formatted(result.message()));
            case FAILED -> ok.setSuccess(false).setMessage("error: Storage error.");
        }).build();
    }

    @Override
    public Flux<Event> findAll(Collection<Filter> filters) {
        return Flux.defer(() -> Flux.fromIterable(store.query(filters))).map(StoredEvent::toEvent);
    }

    @Override
    public Flux<Event> findAllAfterCreatedAtInclusive(XonlyPublicKey author, int kind, Instant createdAt) {
        return findAllAfterCreatedAtInclusiveWithTag(author, kind, createdAt, IndexedTag.d, null);
    }

    /**
     * The store keeps a single version per address.
     */
    @Override
    public Flux<Event> findAllAfterCreatedAtInclusiveWithTag(XonlyPublicKey author, int kind, Instant createdAt,
                                                             IndexedTag tagName, @Nullable String firstTagValue) {
        return Flux.defer(() -> Mono.justOrEmpty(currentVersion(author, kind, tagName, firstTagValue))
                .filter(it -> it.createdAt() >= createdAt.getEpochSecond())
                .map(StoredEvent::toEvent));
    }

    @Override
    public Mono<Void> deleteAllBeforeCreatedAtInclusive(XonlyPublicKey author, int kind, Instant createdAt) {
        return deleteAllBeforeCreatedAtInclusiveWithTag(author, kind, createdAt, IndexedTag.d, null);
    }

    @Override
    public Mono<Void> deleteAllBeforeCreatedAtInclusiveWithTag(XonlyPublicKey author, int kind, Instant createdAt,
                                                               IndexedTag tagName, @Nullable String firstTagValue) {
        return Mono.fromRunnable(() -> currentVersion(author, kind, tagName, firstTagValue)
                .filter(it -> it.createdAt() <= createdAt.getEpochSecond())
                .ifPresent(it -> store.deleteByIds(List.of(it.id()))));
    }

    private Optional<StoredEvent> currentVersion(XonlyPublicKey author, int kind, IndexedTag tagName, @Nullable String firstTagValue) {
        if (tagName != IndexedTag.d) {
            throw new IllegalArgumentException("Events are addressed by their 'd' tag");
        }
        return store.findByAddress(toBytes(author), kind, firstTagValue == null ? "" : firstTagValue);
    }

    @Override
    public Mono<Void> markExpiresAt(EventId eventId, Instant expiresAt) {
        // nothing to do: the store reads the expiration from the event
        return Mono.empty();
    }

    /**
     * Deletion requests are never deleted (NIP-09).
     */
    @Override
    public Mono<Void> deleteAllByEventIds(XonlyPublicKey author, Collection<EventId> deletableEventIds) {
        return Mono.fromRunnable(() -> {
            byte[] pubkey = toBytes(author);
            List<byte[]> ids = new ArrayList<>(deletableEventIds.size());
            for (EventId eventId : deletableEventIds) {
                store.findById(eventId.toByteArray())
                        .filter(it -> Arrays.equals(it.pubkey(), pubkey))
                        .filter(it -> it.kind() != Kinds.kindDeletion.getValue())
                        .ifPresent(it -> ids.add(it.id()));
            }
            store.deleteByIds(ids);
        });
    }

    @Override
    public Mono<Void> deleteAllByEventUris(XonlyPublicKey author, Collection<EventUri> deletableEventUris, Instant createdBeforeInclusive) {
        return Mono.fromRunnable(() -> {
            byte[] pubkey = toBytes(author);
            List<byte[]> ids = new ArrayList<>(deletableEventUris.size());
            for (EventUri uri : deletableEventUris) {
                if (Arrays.equals(uri.getPublicKey(), pubkey)) {
                    store.findByAddress(pubkey, uri.getKind().getValue(), uri.getIdentifier().orElse(""))
                            .filter(it -> it.createdAt() <= createdBeforeInclusive.getEpochSecond())
                            .ifPresent(it -> ids.add(it.id()));
                }
            }
            store.deleteByIds(ids);
        });
    }

    /**
     * Returns whether a deletion request of the author references the event by its id ("e" tag) or - for replaceable
     * and addressable events - by its address ("a" tag), if the request is not older than the event (NIP-09).
     */
    @Override
    public Mono<Boolean> hasDeletionEvent(XonlyPublicKey author, Event event) {
        return Mono.fromCallable(() -> store.isDeleted(event));
    }

    private static byte[] toBytes(XonlyPublicKey publicKey) {
        return publicKey.value.toByteArray();
    }
}
