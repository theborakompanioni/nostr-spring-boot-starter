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

import java.util.Collection;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class DeletionEventHandlerInterceptorTest {

    private static final SimpleSigner SIGNER = SimpleSigner.random();

    private final Nip9Support support = mock(Nip9Support.class);

    private final NostrRequestContext context = mock(NostrRequestContext.class);

    private final DeletionEventHandlerInterceptor sut = new DeletionEventHandlerInterceptor(support);

    @BeforeEach
    void setUp() {
        when(support.deleteAllByEventIds(any(), any())).thenReturn(Mono.empty());
        when(support.deleteAllByEventUris(any(), any())).thenReturn(Mono.empty());
        when(support.hasDeletionEvent(any(), any())).thenReturn(Mono.just(false));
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
        verify(support).deleteAllByEventIds(argThat(it -> isSigner(it)), captor.capture());
        return captor.getValue();
    }

    @SuppressWarnings("unchecked")
    private Collection<EventUri> capturedEventUris() {
        ArgumentCaptor<Collection<EventUri>> captor = ArgumentCaptor.forClass(Collection.class);
        verify(support).deleteAllByEventUris(argThat(it -> isSigner(it)), captor.capture());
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

        sut.postHandle(context, eventRequest(deletion));

        assertThat(capturedEventIds(), containsInAnyOrder(id0, id1));
        verify(support, never()).deleteAllByEventUris(any(), any());
        verify(support, never()).hasDeletionEvent(any(), any());
    }

    @Test
    void itShouldDeduplicateETags() {
        EventId id0 = EventId.random();
        Event deletion = MoreEvents.finalize(SIGNER, emptyDeletionEvent()
                .addTags(MoreTags.e(id0))
                .addTags(MoreTags.e(id0)));

        sut.postHandle(context, eventRequest(deletion));

        assertThat(capturedEventIds(), contains(id0));
    }

    @Test
    void itShouldDeleteEventsReferencedByATags() {
        Event addressable = MoreEvents.finalize(SIGNER, Nip1.createAddressableEvent(SIGNER.getPublicKey(), "addressable", "test"));
        Event deletion = MoreEvents.finalize(SIGNER, Nip9.createDeletionEventForEvent(addressable));

        sut.postHandle(context, eventRequest(deletion));

        EventUri expected = EventUri.of(addressable.getKind(), SIGNER.getPublicKey().value.toHex(), "test");
        assertThat(capturedEventUris(), contains(expected));
        verify(support, never()).deleteAllByEventIds(any(), any());
        verify(support, never()).hasDeletionEvent(any(), any());
    }

    @Test
    void itShouldDeleteEventsReferencedByETagsAndATags() {
        EventId id0 = EventId.random();
        Event deletion = MoreEvents.finalize(SIGNER, emptyDeletionEvent()
                .addTags(MoreTags.e(id0))
                .addTags(MoreTags.a(10_000, SIGNER.getPublicKey())));

        sut.postHandle(context, eventRequest(deletion));

        assertThat(capturedEventIds(), contains(id0));
        assertThat(capturedEventUris(), contains(EventUri.of(10_000, SIGNER.getPublicKey().value.toHex())));
    }

    @Test
    void itShouldNotDeleteAnythingForDeletionEventWithoutETagsOrATags() {
        Event deletion = MoreEvents.finalize(SIGNER, emptyDeletionEvent().addTags(MoreTags.k(1)));

        sut.postHandle(context, eventRequest(deletion));

        verifyNoInteractions(support);
    }

    @Test
    void itShouldSwallowErrorsWhileDeleting() {
        when(support.deleteAllByEventIds(any(), any())).thenReturn(Mono.error(new IllegalStateException("test")));
        when(support.deleteAllByEventUris(any(), any())).thenReturn(Mono.error(new IllegalStateException("test")));

        Event deletion = MoreEvents.finalize(SIGNER, emptyDeletionEvent()
                .addTags(MoreTags.e(EventId.random()))
                .addTags(MoreTags.a(10_000, SIGNER.getPublicKey())));

        sut.postHandle(context, eventRequest(deletion));

        // both are invoked, even if the first one fails
        verify(support).deleteAllByEventIds(any(), any());
        verify(support).deleteAllByEventUris(any(), any());
    }

    @Test
    void itShouldDeleteIncomingEventIfDeletionEventExists() {
        when(support.hasDeletionEvent(any(), any())).thenReturn(Mono.just(true));
        Event event = MoreEvents.createFinalizedTextNote(SIGNER, "GM");

        sut.postHandle(context, eventRequest(event));

        verify(support).hasDeletionEvent(argThat(it -> isSigner(it)), eq(event));
        assertThat(capturedEventIds(), contains(EventId.of(event)));
        verify(support, never()).deleteAllByEventUris(any(), any());
    }

    @Test
    void itShouldNotDeleteIncomingEventIfNoDeletionEventExists() {
        Event event = MoreEvents.createFinalizedTextNote(SIGNER, "GM");

        sut.postHandle(context, eventRequest(event));

        verify(support).hasDeletionEvent(argThat(it -> isSigner(it)), eq(event));
        verify(support, never()).deleteAllByEventIds(any(), any());
        verify(support, never()).deleteAllByEventUris(any(), any());
    }

    @Test
    void itShouldNotDeleteIncomingEventIfDeletionLookupIsEmpty() {
        when(support.hasDeletionEvent(any(), any())).thenReturn(Mono.empty());
        Event event = MoreEvents.createFinalizedTextNote(SIGNER, "GM");

        sut.postHandle(context, eventRequest(event));

        verify(support, never()).deleteAllByEventIds(any(), any());
    }

    @Test
    void itShouldSwallowErrorsWhileLookingUpDeletionEvents() {
        AtomicBoolean subscribed = new AtomicBoolean();
        when(support.hasDeletionEvent(any(), any())).thenReturn(Mono.<Boolean>error(new IllegalStateException("test"))
                .doOnSubscribe(it -> subscribed.set(true)));
        Event event = MoreEvents.createFinalizedTextNote(SIGNER, "GM");

        sut.postHandle(context, eventRequest(event));

        assertThat(subscribed.get(), is(true));
        verify(support, never()).deleteAllByEventIds(any(), any());
    }

    @Test
    void itShouldIgnoreNonEventRequests() {
        Event deletion = MoreEvents.finalize(SIGNER, Nip9.createDeletionEvent(SIGNER.getPublicKey(), List.of(EventId.random())));
        Request auth = Request.newBuilder().setAuth(AuthRequest.newBuilder().setEvent(deletion).build()).build();
        Request req = Request.newBuilder().setReq(ReqRequest.newBuilder().setId("sub0").build()).build();

        sut.postHandle(context, auth);
        sut.postHandle(context, req);

        verifyNoInteractions(support);
    }

    @Test
    void itShouldNotActInPreHandle() throws Exception {
        Event deletion = MoreEvents.finalize(SIGNER, Nip9.createDeletionEvent(SIGNER.getPublicKey(), List.of(EventId.random())));

        assertThat(sut.preHandle(context, eventRequest(deletion)), is(true));

        verifyNoInteractions(support);
    }
}
