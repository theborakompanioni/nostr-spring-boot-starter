package org.tbk.nostr.relay.nip9.interceptor;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.base.EventUri;
import org.tbk.nostr.base.Kinds;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.nips.Nip9;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.nip9.Nip9Support;
import org.tbk.nostr.util.MoreEvents;
import org.tbk.nostr.util.MoreTags;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class DeletionEventHandlerInterceptorTest {

    private static final SimpleSigner SIGNER = SimpleSigner.random();

    private final Nip9Support support = mock(Nip9Support.class);

    private final List<Response> responses = new ArrayList<>();

    private final DeletionEventHandlerInterceptor sut = new DeletionEventHandlerInterceptor(support);

    @BeforeEach
    void setUp() {
        when(support.deleteAllByEventIds(any(), any())).thenReturn(Mono.empty());
        when(support.deleteAllByEventUris(any(), any(), any())).thenReturn(Mono.empty());
        when(support.hasDeletionEvent(any(), any())).thenReturn(Mono.just(false));
    }

    private NostrRequestContext context(Event handledEvent) {
        NostrRequestContext context = mock(NostrRequestContext.class);
        when(context.add(any())).thenAnswer(invocation -> responses.add(invocation.getArgument(0)));
        when(context.getHandledEvent()).thenReturn(Optional.ofNullable(handledEvent));
        return context;
    }

    private static Request eventRequest(Event event) {
        return Request.newBuilder()
                .setEvent(EventRequest.newBuilder().setEvent(event).build())
                .build();
    }

    private static Event.Builder emptyDeletionEvent() {
        return Nip1.createEvent(SIGNER.getPublicKey(), "", Kinds.kindDeletion.getValue());
    }

    @SuppressWarnings("unchecked")
    private Collection<EventId> capturedEventIds() {
        ArgumentCaptor<Collection<EventId>> captor = ArgumentCaptor.forClass(Collection.class);
        verify(support).deleteAllByEventIds(argThat(DeletionEventHandlerInterceptorTest::isSigner), captor.capture());
        return captor.getValue();
    }

    private static boolean isSigner(XonlyPublicKey publicKey) {
        return publicKey.value.equals(SIGNER.getPublicKey().value);
    }

    @Test
    void itShouldDeleteEventsReferencedByETags() {
        EventId id0 = EventId.random();
        EventId id1 = EventId.random();
        Event deletion = MoreEvents.finalize(SIGNER, Nip9.createDeletionEvent(SIGNER.getPublicKey(), List.of(id0, id1)));

        sut.postHandle(context(deletion), eventRequest(deletion));

        assertThat(capturedEventIds(), containsInAnyOrder(id0, id1));
        verify(support, never()).deleteAllByEventUris(any(), any(), any());
    }

    @Test
    void itShouldDeduplicateETags() {
        EventId id0 = EventId.random();
        Event deletion = MoreEvents.finalize(SIGNER, emptyDeletionEvent()
                .addTags(MoreTags.e(id0))
                .addTags(MoreTags.e(id0)));

        sut.postHandle(context(deletion), eventRequest(deletion));

        assertThat(capturedEventIds(), contains(id0));
    }

    @Test
    @SuppressWarnings("unchecked")
    void itShouldDeleteEventsReferencedByATagsUpToCreatedAtOfDeletionEvent() {
        EventUri uri = EventUri.of(30023, SIGNER.getPublicKey().value.toHex(), "test");
        Event deletion = MoreEvents.finalize(SIGNER, emptyDeletionEvent()
                .addTags(MoreTags.a(uri.toString())));

        sut.postHandle(context(deletion), eventRequest(deletion));

        ArgumentCaptor<Collection<EventUri>> captor = ArgumentCaptor.forClass(Collection.class);
        verify(support).deleteAllByEventUris(argThat(DeletionEventHandlerInterceptorTest::isSigner), captor.capture(),
                eq(Instant.ofEpochSecond(deletion.getCreatedAt())));
        assertThat(captor.getValue(), contains(uri));
        verify(support, never()).deleteAllByEventIds(any(), any());
    }

    @Test
    void itShouldNotDeleteAnythingIfDeletionEventHasNotBeenAccepted() {
        Event deletion = MoreEvents.finalize(SIGNER, Nip9.createDeletionEvent(SIGNER.getPublicKey(), List.of(EventId.random())));

        sut.postHandle(context(null), eventRequest(deletion));

        verifyNoInteractions(support);
    }

    @Test
    void itShouldSwallowErrorsWhileDeleting() {
        when(support.deleteAllByEventIds(any(), any())).thenReturn(Mono.error(new IllegalStateException("test")));
        Event deletion = MoreEvents.finalize(SIGNER, Nip9.createDeletionEvent(SIGNER.getPublicKey(), List.of(EventId.random())));

        sut.postHandle(context(deletion), eventRequest(deletion));

        verify(support).deleteAllByEventIds(any(), any());
    }

    @Test
    void itShouldRejectEventIfDeletionEventExists() {
        when(support.hasDeletionEvent(any(), any())).thenReturn(Mono.just(true));
        Event event = MoreEvents.createFinalizedTextNote(SIGNER, "GM");

        boolean proceed = sut.preHandle(context(null), eventRequest(event));

        assertThat(proceed, is(false));
        assertThat(responses, hasSize(1));
        OkResponse ok = responses.getFirst().getOk();
        assertThat(ok.getEventId(), is(event.getId()));
        assertThat(ok.getSuccess(), is(false));
        assertThat(ok.getMessage(), is("blocked: This event has been deleted."));
    }

    @Test
    void itShouldAcceptEventIfNoDeletionEventExists() {
        Event event = MoreEvents.createFinalizedTextNote(SIGNER, "GM");

        boolean proceed = sut.preHandle(context(null), eventRequest(event));

        assertThat(proceed, is(true));
        assertThat(responses, is(empty()));
    }

    @Test
    void itShouldNotLookUpDeletionEventsForDeletionEvents() {
        Event deletion = MoreEvents.finalize(SIGNER, Nip9.createDeletionEvent(SIGNER.getPublicKey(), List.of(EventId.random())));

        boolean proceed = sut.preHandle(context(null), eventRequest(deletion));

        assertThat(proceed, is(true));
        verify(support, never()).hasDeletionEvent(any(), any());
    }

    @Test
    void itShouldIgnoreNonEventRequests() {
        Request req = Request.newBuilder().setReq(ReqRequest.newBuilder().setId("sub").build()).build();

        assertThat(sut.preHandle(context(null), req), is(true));
        sut.postHandle(context(null), req);

        verifyNoInteractions(support);
    }

    @Test
    void itShouldDeleteStoredEventIfDeletionEventHasBeenStoredConcurrently() {
        Event event = MoreEvents.createFinalizedTextNote(SIGNER, "GM");
        // the deletion request has been stored after `preHandle`, but before the event has been stored
        when(support.hasDeletionEvent(any(), any())).thenReturn(Mono.just(false), Mono.just(true));

        assertThat(sut.preHandle(context(null), eventRequest(event)), is(true));
        NostrRequestContext context = context(event);
        sut.postHandle(context, eventRequest(event));

        assertThat(capturedEventIds(), contains(EventId.of(event)));
        // the deleted event must not be passed on to subscribers
        verify(context).clearHandledEvent();
    }

    @Test
    void itShouldNotDeleteStoredEventWithoutDeletionEvent() {
        Event event = MoreEvents.createFinalizedTextNote(SIGNER, "GM");

        NostrRequestContext context = context(event);
        sut.postHandle(context, eventRequest(event));

        verify(support).hasDeletionEvent(any(), any());
        verify(support, never()).deleteAllByEventIds(any(), any());
        verify(context, never()).clearHandledEvent();
    }
}
