package org.tbk.nostr.relay.support;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.EventResponse;
import org.tbk.nostr.proto.ReqRequest;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.relay.EventStreamSupport;
import org.tbk.nostr.relay.NostrWebSocketSession;
import org.tbk.nostr.relay.SubscriptionSupport;
import org.tbk.nostr.relay.SubscriptionSupport.SessionSubscription;
import reactor.core.publisher.Flux;

import java.io.IOException;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class EventToSubscribersTest {

    private static final Event EVENT = Event.newBuilder().setKind(1).setContent("GM").build();

    private final SubscriptionSupport subscriptionSupport = mock(SubscriptionSupport.class);

    private final EventStreamSupport eventStreamSupport = mock(EventStreamSupport.class);

    private static NostrWebSocketSession session(boolean open) {
        NostrWebSocketSession session = mock(NostrWebSocketSession.class);
        when(session.isOpen()).thenReturn(open);
        when(session.getId()).thenReturn("session-" + open);
        return session;
    }

    private static SessionSubscription subscription(NostrWebSocketSession session, String subscriptionId) {
        return new SessionSubscription(session, ReqRequest.newBuilder().setId(subscriptionId).build());
    }

    private static Response expectedResponse(String subscriptionId) {
        return Response.newBuilder()
                .setEvent(EventResponse.newBuilder()
                        .setSubscriptionId(subscriptionId)
                        .setEvent(EVENT)
                        .build())
                .build();
    }

    @Test
    void itShouldRegisterItselfOnEventStreamSupport() {
        EventToSubscribers sut = new EventToSubscribers(subscriptionSupport, eventStreamSupport);

        verify(eventStreamSupport).init(sut);
    }

    @Test
    void itShouldRejectNullSubscriptionSupport() {
        assertThrows(NullPointerException.class, () -> new EventToSubscribers(null, eventStreamSupport));
        verifyNoInteractions(eventStreamSupport);
    }

    @Test
    void itShouldDoNothingWithoutMatchingSubscriptions() {
        when(subscriptionSupport.findMatching(EVENT)).thenReturn(Flux.empty());

        new EventToSubscribers(subscriptionSupport, eventStreamSupport).accept(EVENT);

        verify(subscriptionSupport).findMatching(EVENT);
    }

    @Test
    void itShouldSendEventOnlyToOpenSessions() throws IOException {
        NostrWebSocketSession open = session(true);
        NostrWebSocketSession closed = session(false);
        when(subscriptionSupport.findMatching(EVENT)).thenReturn(Flux.just(
                subscription(open, "sub0"),
                subscription(closed, "sub1")
        ));

        new EventToSubscribers(subscriptionSupport, eventStreamSupport).accept(EVENT);

        verify(open).sendResponseImmediately(expectedResponse("sub0"));
        verify(closed, never()).sendResponseImmediately(any());
    }

    @Test
    void itShouldSendEventForEachMatchingSubscriptionOfSameSession() throws IOException {
        NostrWebSocketSession open = session(true);
        when(subscriptionSupport.findMatching(EVENT)).thenReturn(Flux.just(
                subscription(open, "sub0"),
                subscription(open, "sub1")
        ));

        new EventToSubscribers(subscriptionSupport, eventStreamSupport).accept(EVENT);

        verify(open).sendResponseImmediately(expectedResponse("sub0"));
        verify(open).sendResponseImmediately(expectedResponse("sub1"));
        verify(open, times(2)).sendResponseImmediately(any());
    }

    @Test
    void itShouldSwallowSendErrorsAndContinueWithOtherSessions() throws IOException {
        NostrWebSocketSession failingIo = session(true);
        doThrow(new IOException("test")).when(failingIo).sendResponseImmediately(any());
        NostrWebSocketSession failingRuntime = session(true);
        doThrow(new IllegalStateException("test")).when(failingRuntime).sendResponseImmediately(any());
        NostrWebSocketSession healthy = session(true);

        when(subscriptionSupport.findMatching(EVENT)).thenReturn(Flux.just(
                subscription(failingIo, "sub0"),
                subscription(failingRuntime, "sub1"),
                subscription(healthy, "sub2")
        ));

        EventToSubscribers sut = new EventToSubscribers(subscriptionSupport, eventStreamSupport);
        sut.accept(EVENT);

        verify(failingIo).sendResponseImmediately(expectedResponse("sub0"));
        verify(failingRuntime).sendResponseImmediately(expectedResponse("sub1"));
        verify(healthy).sendResponseImmediately(expectedResponse("sub2"));

        // a subsequent event is still delivered
        when(subscriptionSupport.findMatching(EVENT)).thenReturn(Flux.just(subscription(healthy, "sub2")));
        sut.accept(EVENT);
        verify(healthy, times(2)).sendResponseImmediately(expectedResponse("sub2"));
    }
}
