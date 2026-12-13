package org.tbk.nostr.relay.interceptor;

import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.tbk.nostr.base.SubscriptionId;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.NostrWebSocketSession;
import org.tbk.nostr.relay.SubscriptionSupport;
import org.tbk.nostr.relay.SubscriptionSupport.SessionSubscription;
import org.tbk.nostr.relay.SubscriptionSupport.SubscriptionKey;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.*;

class SubscriptionInterceptorTest {

    private static final NostrWebSocketSession.SessionId SESSION_ID = new NostrWebSocketSession.SessionId("session0");

    private final SubscriptionSupport support = mock(SubscriptionSupport.class);

    private final SubscriptionInterceptor sut = new SubscriptionInterceptor(support);

    private final NostrWebSocketSession session = session();

    private static NostrWebSocketSession session() {
        NostrWebSocketSession session = mock(NostrWebSocketSession.class);
        when(session.getSessionId()).thenReturn(SESSION_ID);
        return session;
    }

    private NostrRequestContext context() {
        NostrRequestContext context = mock(NostrRequestContext.class);
        when(context.getSession()).thenReturn(session);
        return context;
    }

    // the subscription must be added before the stored events are queried: otherwise events stored in the meantime
    // would be missed (neither returned as stored event, nor sent as live event)
    @Test
    void itShouldAddSubscriptionOnReqBeforeHandling() throws Exception {
        ReqRequest req = ReqRequest.newBuilder()
                .setId("sub0")
                .addFilters(Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1)).build())
                .build();

        assertThat(sut.preHandle(context(), Request.newBuilder().setReq(req).build()), is(true));

        SubscriptionKey expectedKey = new SubscriptionKey(SESSION_ID, SubscriptionId.of("sub0"));
        verify(support).add(expectedKey, new SessionSubscription(session, req));
        verifyNoMoreInteractions(support);
    }

    @Test
    void itShouldRemoveSubscriptionOnClose() {
        Request close = Request.newBuilder()
                .setClose(CloseRequest.newBuilder().setId("sub0").build())
                .build();

        sut.postHandle(context(), close);

        verify(support).remove(new SubscriptionKey(SESSION_ID, SubscriptionId.of("sub0")));
        verifyNoMoreInteractions(support);
    }

    @Test
    void itShouldRemoveAllSubscriptionsOfSessionWhenConnectionIsClosed() {
        sut.afterConnectionClosed(session, CloseStatus.NORMAL);

        verify(support).removeAll(SESSION_ID);
        verifyNoMoreInteractions(support);
    }

    @Test
    void itShouldNotAddSubscriptionInPostHandle() {
        Request req = Request.newBuilder()
                .setReq(ReqRequest.newBuilder().setId("sub0").build())
                .build();

        sut.postHandle(context(), req);
        verifyNoInteractions(support);
    }

    @Test
    void itShouldRemoveClosedSubscriptionsAfterRequestCompleted() {
        NostrRequestContext context = context();
        when(context.getClosedSubscriptionIds()).thenReturn(java.util.Set.of("sub0", "", "x".repeat(65)));

        sut.afterRequestCompleted(context);

        verify(support).remove(new SubscriptionKey(SESSION_ID, SubscriptionId.of("sub0")));
        verifyNoMoreInteractions(support);
    }

    @Test
    void itShouldIgnoreOtherRequests() throws Exception {
        Request event = Request.newBuilder()
                .setEvent(EventRequest.newBuilder().setEvent(Event.newBuilder().setKind(1).build()).build())
                .build();
        Request count = Request.newBuilder()
                .setCount(CountRequest.newBuilder().setId("sub0").build())
                .build();

        sut.postHandle(context(), event);
        sut.postHandle(context(), count);
        assertThat(sut.preHandle(context(), event), is(true));
        assertThat(sut.preHandle(context(), count), is(true));

        verifyNoInteractions(support);
    }
}
