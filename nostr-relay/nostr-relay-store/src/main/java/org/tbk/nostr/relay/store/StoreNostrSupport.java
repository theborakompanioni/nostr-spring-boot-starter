package org.tbk.nostr.relay.store;

import com.google.protobuf.ByteString;
import fr.acinq.bitcoin.XonlyPublicKey;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.base.EventUri;
import org.tbk.nostr.base.IndexedTag;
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
import java.util.Collection;
import java.util.Optional;

import static java.util.Objects.requireNonNull;

/**
 * Stores and reads events through the {@link EventStore}.
 *
 * <p>The store applies the rules of replaceable events, deletion requests and expirations when an event is stored:
 * the checks and deletes asked for by the relay's interceptors do nothing.
 */
public class StoreNostrSupport implements NostrSupport, Nip1Support, Nip9Support, Nip40Support {

    // the event of a client that is being stored by this thread: it is passed on to subscribers later
    private static final ScopedValue<ByteString> RECEIVING = ScopedValue.newInstance();

    private final EventStore store;

    public StoreNostrSupport(EventStore store) {
        this.store = requireNonNull(store);
    }

    @Override
    public Mono<OkResponse> createEvent(Event event) {
        return Mono.fromCallable(() -> ScopedValue.where(RECEIVING, event.getId()).call(() -> store(event)));
    }

    /**
     * Stores an event of the application: {@link StoreEventStreamSupport} passes it on to subscribers after the commit.
     */
    public OkResponse store(Event event) {
        return toOkResponse(event, store.ingest(event));
    }

    static boolean isReceiving(StoredEvent event) {
        return RECEIVING.isBound() && RECEIVING.get().equals(ByteString.copyFrom(event.id()));
    }

    static OkResponse toOkResponse(Event event, IngestResult result) {
        OkResponse.Builder ok = OkResponse.newBuilder().setEventId(event.getId());
        OkResponse.Builder answered = switch (result.status()) {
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
        };
        return answered.build();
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
        return Mono.empty();
    }

    @Override
    public Mono<Void> deleteAllBeforeCreatedAtInclusiveWithTag(XonlyPublicKey author, int kind, Instant createdAt,
                                                               IndexedTag tagName, @Nullable String firstTagValue) {
        return Mono.empty();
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

    @Override
    public Mono<Void> deleteAllByEventIds(XonlyPublicKey author, Collection<EventId> deletableEventIds) {
        return Mono.empty();
    }

    @Override
    public Mono<Void> deleteAllByEventUris(XonlyPublicKey author, Collection<EventUri> deletableEventUris, Instant createdBeforeInclusive) {
        return Mono.empty();
    }

    /**
     * Always {@code false}: the store refuses deleted events itself.
     */
    @Override
    public Mono<Boolean> hasDeletionEvent(XonlyPublicKey author, Event event) {
        return Mono.just(false);
    }

    private static byte[] toBytes(XonlyPublicKey publicKey) {
        return publicKey.value.toByteArray();
    }
}
