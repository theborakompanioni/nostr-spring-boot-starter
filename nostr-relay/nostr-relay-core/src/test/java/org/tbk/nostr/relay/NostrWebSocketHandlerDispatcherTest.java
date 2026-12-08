package org.tbk.nostr.relay;

import org.junit.jupiter.api.Test;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.tbk.nostr.proto.NoticeResponse;
import org.tbk.nostr.proto.Response;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class NostrWebSocketHandlerDispatcherTest {

    private static Response notice(int i) {
        return Response.newBuilder().setNotice(NoticeResponse.newBuilder().setMessage("notice" + i).build()).build();
    }

    /**
     * Messages are sent after the request has been handled completely (incl. all interceptors), e.g. so that a
     * subscription is registered before stored events and EOSE reach the client.
     */
    @Test
    void itShouldSendQueuedMessagesAfterHandlingInOrder() throws Exception {
        List<String> sent = new ArrayList<>();
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn("session0");
        doAnswer(invocation -> {
            sent.add(((TextMessage) invocation.getArgument(0)).getPayload());
            return null;
        }).when(session).sendMessage(any());

        AtomicInteger sentWhileHandling = new AtomicInteger(-1);
        NostrWebSocketHandler handler = mock(NostrWebSocketHandler.class);
        doAnswer(invocation -> {
            NostrRequestContext context = invocation.getArgument(0);
            IntStream.range(0, 250).forEach(i -> context.add(notice(i)));
            sentWhileHandling.set(sent.size());
            return null;
        }).when(handler).handleReqMessage(any(), any());

        NostrWebSocketHandlerDispatcher sut = new NostrWebSocketHandlerDispatcher(
                new NostrRequestHandlerExecutionChain(List.of()), handler, List.of(), List.of());

        sut.handleMessage(session, new TextMessage("[\"REQ\",\"sub0\",{}]"));

        assertThat(sentWhileHandling.get(), is(0));
        assertThat(sent, hasSize(250));
        for (int i = 0; i < 250; i++) {
            assertThat(sent.get(i), containsString("\"notice" + i + "\""));
        }
    }
}
