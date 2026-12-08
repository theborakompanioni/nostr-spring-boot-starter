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

    @Test
    void itShouldAddSubscriptionOnReq() {
        ReqRequest req = ReqRequest.newBuilder()
                .setId("sub0")
                .addFilters(Filter.newBuilder().addKinds(1).build())
                .build();

        sut.postHandle(context(), Request.newBuilder().setReq(req).build());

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
    void itShouldNotAddSubscriptionInPreHandle() throws Exception {
        Request req = Request.newBuilder()
                .setReq(ReqRequest.newBuilder().setId("sub0").build())
                .build();

        assertThat(sut.preHandle(context(), req), is(true));
        verifyNoInteractions(support);
    }

    @Test
    void itShouldIgnoreOtherRequests() {
        Request event = Request.newBuilder()
                .setEvent(EventRequest.newBuilder().setEvent(Event.newBuilder().setKind(1).build()).build())
                .build();
        Request count = Request.newBuilder()
                .setCount(CountRequest.newBuilder().setId("sub0").build())
                .build();

        sut.postHandle(context(), event);
        sut.postHandle(context(), count);

        verifyNoInteractions(support);
    }
}
