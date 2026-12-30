package org.tbk.nostr.relay.nip1.interceptor;

import fr.acinq.bitcoin.XonlyPublicKey;
import lombok.Getter;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.base.IndexedTag;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.interceptor.RequestHandlerInterceptor;
import org.tbk.nostr.relay.nip1.Nip1Support;
import org.tbk.nostr.util.MoreEvents;
import org.tbk.nostr.util.MorePublicKeys;
import org.tbk.nostr.util.MoreTags;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

@Slf4j
@RequiredArgsConstructor
public class ReplaceableEventInterceptor implements RequestHandlerInterceptor {

    private static final Comparator<Event> LATEST_VERSION_FIRST = Comparator
            .comparingLong(Event::getCreatedAt).reversed()
            .thenComparing(EventId::of);

    @NonNull
    private final Nip1Support support;

    @Override
    public boolean preHandle(NostrRequestContext context, Request request) {
        if (request.getKindCase() == Request.KindCase.EVENT) {
            return handleEvent(context, request.getEvent().getEvent());
        }
        return true;
    }

    /**
     * Removes all but the latest version after the event has been handled (i.e. stored): doing so before storing the
     * event would lose both versions, if the event is not stored after all (e.g. if rejected by a subsequent
     * interceptor or on storage errors).
     */
    @Override
    public void postHandle(NostrRequestContext context, Request request) {
        if (request.getKindCase() == Request.KindCase.EVENT) {
            Event event = request.getEvent().getEvent();
            if (Nip1.isReplaceableEvent(event) || Nip1.isAddressableEvent(event)) {
                boolean latest = deleteAllButLatestVersion(event);
                if (!latest) {
                    // a newer version has been stored concurrently: this one must not be passed on to subscribers
                    context.clearHandledEvent();
                }
            }
        }
    }

    private boolean handleEvent(NostrRequestContext context, Event event) {
        if (Nip1.isReplaceableEvent(event) || Nip1.isAddressableEvent(event)) {
            XonlyPublicKey publicKey = MorePublicKeys.fromEvent(event);

            Instant eventCreatedAt = Instant.ofEpochSecond(event.getCreatedAt());

            List<Event> newerExistingEvents = findExistingReplaceableEventsWithCreatedAfterOrEqual(event, publicKey, eventCreatedAt);

            Optional<ReplaceableError> replaceableErrorOrEmpty = checkReplaceableEventRules(event, newerExistingEvents);

            if (replaceableErrorOrEmpty.isPresent()) {
                // the event is not stored: NIP-01 requires only the latest version to be stored. It is not invalid,
                // though, and must not be sent again by the client - hence responding like other relays do on
                // duplicates (OK with "true").
                context.add(Response.newBuilder()
                        .setOk(OkResponse.newBuilder()
                                .setEventId(event.getId())
                                .setSuccess(true)
                                .setMessage(replaceableErrorOrEmpty.get().getMessage())
                                .build())
                        .build());
                return false;
            }
        }

        return true;
    }

    /**
     * Deletes all stored versions of the given event, except the latest one (NIP-01: the one with the highest
     * {@code created_at} - and the lowest id, in case of equal timestamps). The latest version might be another one
     * than the given event (e.g. one stored concurrently), or none at all (e.g. if the given event has not been stored).
     *
     * @return {@code true} if the given event is the latest stored version, {@code false} if a newer version exists
     *     (even if the given event has been deleted by another thread before)
     */
    private boolean deleteAllButLatestVersion(Event event) {
        XonlyPublicKey publicKey = MorePublicKeys.fromEvent(event);

        List<Event> versions = findExistingReplaceableEventsWithCreatedAfterOrEqual(event, publicKey, Instant.EPOCH);
        Optional<Event> latest = versions.stream().min(LATEST_VERSION_FIRST);

        List<EventId> obsoleteEventIds = versions.stream()
                .filter(it -> !it.getId().equals(latest.orElseThrow().getId()))
                .map(EventId::of)
                .distinct()
                .toList();

        if (!obsoleteEventIds.isEmpty()) {
            support.deleteAllByEventIds(publicKey, obsoleteEventIds)
                    .block(Duration.ofSeconds(60));
        }

        return latest.filter(it -> it.getId().equals(event.getId())).isPresent();
    }

    private List<Event> findExistingReplaceableEventsWithCreatedAfterOrEqual(Event event, XonlyPublicKey publicKey, Instant eventCreatedAt) {
        if (Nip1.isReplaceableEvent(event)) {
            return support
                    .findAllAfterCreatedAtInclusive(publicKey, event.getKind(), eventCreatedAt)
                    .collectList()
                    .blockOptional(Duration.ofSeconds(60))
                    .orElseThrow(() -> new IllegalStateException("Error while replacing events: Fetch phase."));
        } else if (Nip1.isAddressableEvent(event)) {
            IndexedTag identifier = IndexedTag.d;

            TagValue identifierTag = MoreTags.findByNameSingle(event, identifier)
                    .orElseThrow(() -> new IllegalStateException("Error while replacing events: Missing or conflicting '%s' tag.".formatted(identifier.name())));

            String firstIdentifierValueOrNull = identifierTag.getValuesCount() == 0 ? null : identifierTag.getValues(0);

            return support
                    .findAllAfterCreatedAtInclusiveWithTag(publicKey, event.getKind(), eventCreatedAt, identifier, firstIdentifierValueOrNull)
                    .collectList()
                    .blockOptional(Duration.ofSeconds(60))
                    .orElseThrow(() -> new IllegalStateException("Error while replacing events: Fetch phase."));
        } else {
            throw new IllegalStateException("Only pass replaceable events to this function");
        }
    }

    @Getter
    @RequiredArgsConstructor
    enum ReplaceableError {
        NEWER_VERSION("duplicate: A newer version of this event already exists."),
        LOWER_ID("duplicate: A version of this event with the same timestamp and a lower id already exists.");

        @NonNull
        private final String message;
    }

    private Optional<ReplaceableError> checkReplaceableEventRules(Event event, List<Event> existingEvents) {
        if (!existingEvents.isEmpty()) {
            if (existingEvents.size() > 1) {
                log.warn("Found {} replaceable events, when there should only be at most one such event: {}",
                        existingEvents.size(),
                        event);
            }

            List<Event> existingEventsWithSameCreatedAt = existingEvents.stream()
                    .filter(it -> it.getCreatedAt() == event.getCreatedAt())
                    .toList();

            if (existingEvents.size() != existingEventsWithSameCreatedAt.size()) {
                return Optional.of(ReplaceableError.NEWER_VERSION);
            }

            // From NIP-01:
            // "In case of replaceable events with the same timestamp, the event with the lowest id
            // (first in lexical order) should be retained, and the other discarded."
            List<EventId> eventIds = existingEventsWithSameCreatedAt.stream()
                    .map(EventId::of)
                    .toList();

            EventId incomingEventId = EventId.of(event);
            Optional<EventId> lowestEventId = MoreEvents.findLowestEventId(Stream.concat(eventIds.stream(), Stream.of(incomingEventId)).toList());
            if (lowestEventId.isPresent() && !lowestEventId.get().equals(incomingEventId)) {
                return Optional.of(ReplaceableError.LOWER_ID);
            }
        }
        return Optional.empty();
    }
}
