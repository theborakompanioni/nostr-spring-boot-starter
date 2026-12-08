package org.tbk.nostr.relay.nip9.interceptor;

import fr.acinq.bitcoin.XonlyPublicKey;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.base.EventUri;
import org.tbk.nostr.base.IndexedTag;
import org.tbk.nostr.nips.Nip9;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.proto.TagValue;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.interceptor.RequestHandlerInterceptor;
import org.tbk.nostr.relay.nip9.Nip9Support;
import org.tbk.nostr.util.MorePublicKeys;
import org.tbk.nostr.util.MoreTags;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Applies deletion requests (NIP-09).
 *
 * <ul>
 *     <li>Events that have been deleted are rejected when they are published (again), so that they are neither
 *     stored nor passed on to subscribers ("Relays SHOULD delete or stop publishing any referenced events").</li>
 *     <li>Once a deletion request has been accepted, the referenced events of the same author are deleted: events
 *     referenced by id ({@code e} tags) and all versions of events referenced by their coordinates ({@code a} tags)
 *     up to the {@code created_at} of the deletion request. Deletion requests themselves are never deleted.</li>
 * </ul>
 *
 * <p>Deletions are applied before the {@code OK} response is sent, so that clients will not receive deleted events
 * after their deletion request has been acknowledged.
 */
@Slf4j
@RequiredArgsConstructor
public class DeletionEventHandlerInterceptor implements RequestHandlerInterceptor {

    private static final Duration TIMEOUT = Duration.ofSeconds(60);

    @NonNull
    private final Nip9Support support;

    @Override
    public boolean preHandle(NostrRequestContext context, Request request) {
        if (request.getKindCase() != Request.KindCase.EVENT) {
            return true;
        }

        Event event = request.getEvent().getEvent();
        if (Nip9.isDeletionEvent(event)) {
            return true;
        }

        boolean deleted = Boolean.TRUE.equals(support.hasDeletionEvent(MorePublicKeys.fromEvent(event), event).block(TIMEOUT));
        if (deleted) {
            log.debug("Rejecting event {}: Found deletion event.", event.getId());

            context.add(Response.newBuilder()
                    .setOk(OkResponse.newBuilder()
                            .setEventId(event.getId())
                            .setSuccess(false)
                            .setMessage("blocked: This event has been deleted.")
                            .build())
                    .build());
            return false;
        }

        return true;
    }

    @Override
    public void postHandle(NostrRequestContext context, Request request) {
        if (request.getKindCase() == Request.KindCase.EVENT) {
            context.getHandledEvent().ifPresent(event -> {
                if (Nip9.isDeletionEvent(event)) {
                    doOnDeletionEventCreated(event);
                } else if (doOnEventCreated(event)) {
                    // the event has been deleted: it must not be passed on to subscribers
                    context.clearHandledEvent();
                }
            });
        }
    }

    /**
     * A deletion request might have been stored (and applied) concurrently, after the check in {@link #preHandle}
     * but before the event has been stored: the event is deleted in this case.
     *
     * @return {@code true} if the event has been deleted
     */
    private boolean doOnEventCreated(Event event) {
        XonlyPublicKey publicKey = MorePublicKeys.fromEvent(event);
        try {
            boolean deleted = Boolean.TRUE.equals(support.hasDeletionEvent(publicKey, event).block(TIMEOUT));
            if (deleted) {
                log.debug("Found deletion event for event {} after it has been stored.", event.getId());
                support.deleteAllByEventIds(publicKey, Set.of(EventId.of(event))).block(TIMEOUT);
            }
            return deleted;
        } catch (Exception e) {
            log.warn("Error while checking deletion events of event {}: {}", event.getId(), e.getMessage());
            return false;
        }
    }

    private void doOnDeletionEventCreated(Event event) {
        XonlyPublicKey publicKey = MorePublicKeys.fromEvent(event);

        Set<EventId> deletableEventIds = MoreTags.findByName(event, IndexedTag.e).stream()
                .filter(it -> it.getValuesCount() > 0)
                .map(it -> it.getValues(0))
                .map(EventId::fromHex)
                .collect(Collectors.toSet());

        Set<EventUri> deletableEventUris = MoreTags.findByName(event, IndexedTag.a).stream()
                .filter(it -> it.getValuesCount() > 0)
                .map(TagValue::getValuesList)
                .map(List::getFirst)
                .map(EventUri::parse)
                .collect(Collectors.toSet());

        try {
            if (!deletableEventIds.isEmpty()) {
                support.deleteAllByEventIds(publicKey, deletableEventIds).block(TIMEOUT);
            }
            if (!deletableEventUris.isEmpty()) {
                Instant createdAt = Instant.ofEpochSecond(event.getCreatedAt());
                support.deleteAllByEventUris(publicKey, deletableEventUris, createdAt).block(TIMEOUT);
            }
            log.debug("Marked events as deleted based on deletion event {}.", event.getId());
        } catch (Exception e) {
            log.warn("Error while marking events as deleted based on deletion event {}: {}", event.getId(), e.getMessage());
        }
    }
}
