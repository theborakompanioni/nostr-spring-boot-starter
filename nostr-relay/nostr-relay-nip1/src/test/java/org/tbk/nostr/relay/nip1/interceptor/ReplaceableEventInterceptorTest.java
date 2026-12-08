package org.tbk.nostr.relay.nip1.interceptor;

import com.google.protobuf.ByteString;
import fr.acinq.bitcoin.XonlyPublicKey;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.base.IndexedTag;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.EventRequest;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.proto.TagValue;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.nip1.Nip1Support;
import org.tbk.nostr.util.MoreEvents;
import org.tbk.nostr.util.MoreTags;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import javax.annotation.Nullable;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Predicate;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

class ReplaceableEventInterceptorTest {

    private static final SimpleSigner AUTHOR = SimpleSigner.random();

    private static final int REPLACEABLE_KIND = 10_002;

    private static final int ADDRESSABLE_KIND = 30_023;

    private final InMemoryNip1Support support = new InMemoryNip1Support();

    private final ReplaceableEventInterceptor sut = new ReplaceableEventInterceptor(support);

    private final List<Response> responses = new ArrayList<>();

    private final NostrRequestContext context = createContext();

    private NostrRequestContext createContext() {
        NostrRequestContext context = mock(NostrRequestContext.class);
        doAnswer(invocation -> responses.add(invocation.getArgument(0))).when(context).add(any());
        return context;
    }

    private static Event replaceable(long createdAt) {
        return MoreEvents.finalize(AUTHOR, Event.newBuilder()
                .setPubkey(ByteString.copyFrom(AUTHOR.getPublicKey().value.toByteArray()))
                .setKind(REPLACEABLE_KIND)
                .setCreatedAt(createdAt)
                .setContent("version " + createdAt));
    }

    private static Event addressable(long createdAt, String identifier) {
        return MoreEvents.finalize(AUTHOR, Event.newBuilder()
                .setPubkey(ByteString.copyFrom(AUTHOR.getPublicKey().value.toByteArray()))
                .setKind(ADDRESSABLE_KIND)
                .setCreatedAt(createdAt)
                .addTags(TagValue.newBuilder().setName(IndexedTag.d.name()).addValues(identifier).build())
                .setContent("version " + createdAt));
    }

    private static Request eventRequest(Event event) {
        return Request.newBuilder().setEvent(EventRequest.newBuilder().setEvent(event).build()).build();
    }

    /**
     * Simulates handling the event: preHandle, storing the event (if not refused), postHandle.
     */
    private boolean handle(Event event) {
        Request request = eventRequest(event);
        boolean proceed = sut.preHandle(context, request);
        if (proceed) {
            support.store(event);
            sut.postHandle(context, request);
        }
        return proceed;
    }

    @Test
    void itShouldReplaceOlderVersion() {
        Event older = replaceable(1_000);
        Event newer = replaceable(2_000);

        assertThat(handle(older), is(true));
        assertThat(handle(newer), is(true));

        assertThat(support.stored(), contains(newer));
        assertThat(responses, is(empty()));
    }

    @Test
    void itShouldRefuseOlderVersionWithOkTrue() {
        Event older = replaceable(1_000);
        Event newer = replaceable(2_000);

        assertThat(handle(newer), is(true));
        assertThat(handle(older), is(false));

        assertThat(support.stored(), contains(newer));
        assertThat(responses, hasSize(1));
        assertThat(responses.getFirst().getOk().getSuccess(), is(true));
        assertThat(responses.getFirst().getOk().getMessage(), startsWith("duplicate:"));
    }

    // NIP-01: "In case of replaceable events with the same timestamp, the event with the lowest id (first in lexical
    // order) should be retained, and the other discarded."
    @Test
    void itShouldKeepLowestIdOnEqualTimestamps() {
        Event first = replaceable(1_000);
        Event second = MoreEvents.finalize(AUTHOR, first.toBuilder().setContent("other content"));
        Event lower = EventId.of(first).compareTo(EventId.of(second)) < 0 ? first : second;
        Event higher = lower == first ? second : first;

        assertThat(handle(higher), is(true));
        assertThat(handle(lower), is(true));
        assertThat(support.stored(), contains(lower));

        assertThat(handle(higher), is(false));
        assertThat(support.stored(), contains(lower));
    }

    // the former version must not be deleted before the new version has been stored: otherwise both are lost if
    // storing the new version fails (or it is refused by a subsequent interceptor).
    @Test
    void itShouldNotDeleteFormerVersionIfNewVersionIsNotStored() {
        Event older = replaceable(1_000);
        Event newer = replaceable(2_000);

        assertThat(handle(older), is(true));

        assertThat(sut.preHandle(context, eventRequest(newer)), is(true));
        // storing fails: the handler throws, i.e. postHandle is not invoked

        assertThat(support.stored(), contains(older));
    }

    // a newer version stored concurrently (after `preHandle`) replaces the handled event: the handled event is deleted
    // and must not be passed on to subscribers
    @Test
    void itShouldClearHandledEventIfNewerVersionHasBeenStoredConcurrently() {
        Event older = replaceable(1_000);
        Event newer = replaceable(2_000);

        Request request = eventRequest(older);
        assertThat(sut.preHandle(context, request), is(true));
        support.store(newer); // stored concurrently
        support.store(older);
        sut.postHandle(context, request);

        assertThat(support.stored(), contains(newer));
        org.mockito.Mockito.verify(context).clearHandledEvent();
    }

    // the newer version stored concurrently might also have deleted the handled event already (its postHandle ran
    // first): the handled event must not be passed on to subscribers either
    @Test
    void itShouldClearHandledEventIfAlreadyDeletedByNewerVersion() {
        Event older = replaceable(1_000);
        Event newer = replaceable(2_000);

        Request request = eventRequest(older);
        assertThat(sut.preHandle(context, request), is(true));
        support.store(older);
        assertThat(handle(newer), is(true)); // stored and handled concurrently: deletes the older version
        assertThat(support.stored(), contains(newer));

        sut.postHandle(context, request);

        assertThat(support.stored(), contains(newer));
        org.mockito.Mockito.verify(context).clearHandledEvent();
    }

    @Test
    void itShouldNotClearHandledEventWhenReplacingOlderVersion() {
        assertThat(handle(replaceable(1_000)), is(true));
        assertThat(handle(replaceable(2_000)), is(true));

        org.mockito.Mockito.verify(context, org.mockito.Mockito.never()).clearHandledEvent();
    }

    @Test
    void itShouldNotDeleteCurrentVersionWhenSentAgain() {
        Event event = replaceable(1_000);

        assertThat(handle(event), is(true));
        assertThat(handle(event), is(true)); // the store reports a duplicate

        assertThat(support.stored(), contains(event));
    }

    @Test
    void itShouldOnlyReplaceAddressableEventsWithSameIdentifier() {
        Event a1 = addressable(1_000, "a");
        Event b1 = addressable(1_000, "b");
        Event a2 = addressable(2_000, "a");

        assertThat(handle(a1), is(true));
        assertThat(handle(b1), is(true));
        assertThat(handle(a2), is(true));

        assertThat(support.stored(), containsInAnyOrder(b1, a2));
    }

    @Test
    void itShouldIgnoreRegularEvents() {
        Event note = MoreEvents.finalize(AUTHOR, Event.newBuilder()
                .setPubkey(ByteString.copyFrom(AUTHOR.getPublicKey().value.toByteArray()))
                .setKind(1)
                .setCreatedAt(1_000)
                .setContent("GM"));
        Event otherNote = MoreEvents.finalize(AUTHOR, note.toBuilder().setCreatedAt(2_000));

        assertThat(handle(note), is(true));
        assertThat(handle(otherNote), is(true));

        assertThat(support.stored(), containsInAnyOrder(note, otherNote));
    }

    private static final class InMemoryNip1Support implements Nip1Support {
        private final List<Event> events = new ArrayList<>();

        void store(Event event) {
            if (!events.contains(event)) {
                events.add(event);
            }
        }

        List<Event> stored() {
            return List.copyOf(events);
        }

        private Predicate<Event> matches(XonlyPublicKey author, int kind) {
            return it -> it.getPubkey().equals(ByteString.copyFrom(author.value.toByteArray())) && it.getKind() == kind;
        }

        private static Predicate<Event> hasFirstTagValue(IndexedTag tagName, @Nullable String firstTagValue) {
            return it -> MoreTags.findByName(it, tagName).stream()
                    .findFirst()
                    .map(tag -> tag.getValuesCount() == 0 ? null : tag.getValues(0))
                    .map(value -> value.equals(firstTagValue))
                    .orElse(firstTagValue == null);
        }

        @Override
        public Flux<Event> findAllAfterCreatedAtInclusive(XonlyPublicKey author, int kind, Instant createdAt) {
            return Flux.fromIterable(events.stream()
                    .filter(matches(author, kind))
                    .filter(it -> it.getCreatedAt() >= createdAt.getEpochSecond())
                    .toList());
        }

        @Override
        public Flux<Event> findAllAfterCreatedAtInclusiveWithTag(XonlyPublicKey author, int kind, Instant createdAt, IndexedTag tagName, @Nullable String firstTagValue) {
            return findAllAfterCreatedAtInclusive(author, kind, createdAt).filter(hasFirstTagValue(tagName, firstTagValue));
        }

        @Override
        public Mono<Void> deleteAllBeforeCreatedAtInclusive(XonlyPublicKey author, int kind, Instant createdAt) {
            return Mono.fromRunnable(() -> events.removeIf(matches(author, kind)
                    .and(it -> it.getCreatedAt() <= createdAt.getEpochSecond())));
        }

        @Override
        public Mono<Void> deleteAllBeforeCreatedAtInclusiveWithTag(XonlyPublicKey author, int kind, Instant createdAt, IndexedTag tagName, @Nullable String firstTagValue) {
            return Mono.fromRunnable(() -> events.removeIf(matches(author, kind)
                    .and(it -> it.getCreatedAt() <= createdAt.getEpochSecond())
                    .and(hasFirstTagValue(tagName, firstTagValue))));
        }

        @Override
        public Mono<Void> deleteAllByEventIds(XonlyPublicKey author, Collection<EventId> eventIds) {
            return Mono.fromRunnable(() -> events.removeIf(it -> it.getPubkey().equals(ByteString.copyFrom(author.value.toByteArray()))
                                                                  && eventIds.contains(EventId.of(it))));
        }
    }
}
