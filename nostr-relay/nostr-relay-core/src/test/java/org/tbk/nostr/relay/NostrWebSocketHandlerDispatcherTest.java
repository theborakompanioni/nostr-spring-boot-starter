package org.tbk.nostr.relay;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.relay.request.NostrRequestReader;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.relay.interceptor.RequestHandlerInterceptor;
import org.tbk.nostr.relay.interceptor.SubscriptionInterceptor;
import org.tbk.nostr.relay.support.SimpleSubscriptionSupport;
import org.tbk.nostr.util.MoreEvents;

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
    // responses are sent after the message has been handled completely (e.g. an OK after all interceptors have been
    // invoked), in order - large responses (e.g. many stored events of a REQ) are sent in batches while handling, so
    // that they need not be held in memory completely
    @Test
    void itShouldSendResponsesInOrder() throws Exception {
        List<String> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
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
                new NostrRequestReader(100, 1000), new NostrRequestHandlerExecutionChain(List.of()), handler, List.of(), List.of(), List.of());

        sut.handleMessage(session, new TextMessage("[\"REQ\",\"sub0\",{}]"));

        assertThat("small responses are buffered", sentWhileHandling.get(), is(0));
        assertThat(sent, hasSize(250));
        for (int i = 0; i < 250; i++) {
            assertThat(sent.get(i), containsString("\"notice" + i + "\""));
        }
    }

    // large responses (e.g. many stored events of a REQ) are sent while handling the message, so that the memory
    // needed is bounded (instead of buffering all responses till the message has been handled)
    @Test
    void itShouldSendLargeResponsesWhileHandling() throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        List<String> sent = captureSentMessages(session);

        String largeMessage = "x".repeat(1_000);
        int count = 2 * NostrWebSocketHandlerDispatcher.WebSocketSessionWrapper.BUFFER_FLUSH_THRESHOLD / largeMessage.length();
        AtomicInteger sentWhileHandling = new AtomicInteger(-1);
        NostrWebSocketHandler handler = mock(NostrWebSocketHandler.class);
        doAnswer(invocation -> {
            NostrRequestContext context = invocation.getArgument(0);
            for (int i = 0; i < count; i++) {
                context.add(Response.newBuilder()
                        .setNotice(NoticeResponse.newBuilder().setMessage(largeMessage).build())
                        .build());
            }
            long deadline = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
            while (sent.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            sentWhileHandling.set(sent.size());
            return null;
        }).when(handler).handleReqMessage(any(), any());

        NostrWebSocketHandlerDispatcher sut = new NostrWebSocketHandlerDispatcher(
                new NostrRequestReader(100, 1000), new NostrRequestHandlerExecutionChain(List.of()), handler, List.of(), List.of(), List.of());

        sut.handleMessage(session, new TextMessage("[\"REQ\",\"sub0\",{}]"));

        assertThat(sentWhileHandling.get(), is(greaterThan(0)));
        assertThat(sent, hasSize(count));
    }

    private static List<String> captureSentMessages(WebSocketSession session) throws Exception {
        List<String> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
        when(session.getId()).thenReturn("session0");
        when(session.isOpen()).thenReturn(true);
        doAnswer(invocation -> {
            sent.add(((TextMessage) invocation.getArgument(0)).getPayload());
            return null;
        }).when(session).sendMessage(any());
        return sent;
    }

    private static Response closed(String subscriptionId, String message) {
        return Response.newBuilder()
                .setClosed(ClosedResponse.newBuilder().setSubscriptionId(subscriptionId).setMessage(message).build())
                .build();
    }

    private static long countMatching(SimpleSubscriptionSupport support) {
        Event event = MoreEvents.createFinalizedTextNote(SimpleSigner.random(), "GM");
        return support.findMatching(event).count().blockOptional().orElseThrow();
    }

    /**
     * An error occurring after a response has been added (e.g. in an interceptor invoked after the event has been
     * stored) must not lead to a second, contradicting OK message.
     */
    @Test
    void itShouldNotContradictAnOkMessageOnErrorsAfterHandling() throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        List<String> sent = captureSentMessages(session);

        NostrWebSocketHandler handler = mock(NostrWebSocketHandler.class);
        doAnswer(invocation -> {
            NostrRequestContext context = invocation.getArgument(0);
            EventRequest request = invocation.getArgument(1);
            context.add(Response.newBuilder().setOk(OkResponse.newBuilder()
                    .setEventId(request.getEvent().getId())
                    .setSuccess(true)
                    .build()).build());
            return null;
        }).when(handler).handleEventMessage(any(), any());

        RequestHandlerInterceptor failingInterceptor = new RequestHandlerInterceptor() {
            @Override
            public void postHandle(NostrRequestContext context, Request request) {
                throw new IllegalStateException("Test");
            }
        };

        NostrWebSocketHandlerDispatcher sut = new NostrWebSocketHandlerDispatcher(new NostrRequestReader(100, 1000),
                new NostrRequestHandlerExecutionChain(List.of(failingInterceptor)), handler, List.of(), List.of(), List.of());

        Event event = MoreEvents.createFinalizedTextNote(SimpleSigner.random(), "GM");
        sut.handleMessage(session, new TextMessage("[\"EVENT\",%s]".formatted(org.tbk.nostr.proto.json.JsonWriter.toJson(event))));

        assertThat(sent, hasSize(1));
        assertThat(sent.getFirst(), org.hamcrest.Matchers.startsWith("[\"OK\""));
        assertThat(sent.getFirst(), containsString("true"));
    }

    /**
     * An error occurring without a response having been added must lead to the response required by NIP-01.
     */
    @Test
    void itShouldRespondWithOkOnErrorsWhileHandlingEvents() throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        List<String> sent = captureSentMessages(session);

        NostrWebSocketHandler handler = mock(NostrWebSocketHandler.class);
        doThrow(new IllegalStateException("Test")).when(handler).handleEventMessage(any(), any());

        NostrWebSocketHandlerDispatcher sut = new NostrWebSocketHandlerDispatcher(new NostrRequestReader(100, 1000),
                new NostrRequestHandlerExecutionChain(List.of()), handler, List.of(), List.of(), List.of());

        Event event = MoreEvents.createFinalizedTextNote(SimpleSigner.random(), "GM");
        sut.handleMessage(session, new TextMessage("[\"EVENT\",%s]".formatted(org.tbk.nostr.proto.json.JsonWriter.toJson(event))));

        assertThat(sent, hasSize(1));
        assertThat(sent.getFirst(), containsString("false"));
        assertThat(sent.getFirst(), containsString("error: Internal error."));
    }

    /**
     * NIP-01: a REQ with the id of an existing subscription replaces it - a refused REQ (here: unreadable filter)
     * must not leave the former subscription active.
     */
    @Test
    void itShouldRemoveFormerSubscriptionOnUnreadableReqWithSameId() throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        List<String> sent = captureSentMessages(session);

        NostrWebSocketHandler handler = mock(NostrWebSocketHandler.class);
        doAnswer(invocation -> {
            NostrRequestContext context = invocation.getArgument(0);
            Exception e = invocation.getArgument(2);
            context.add(closed("sub", e.getMessage()));
            return null;
        }).when(handler).handleParseError(any(), any(), any());

        SimpleSubscriptionSupport support = new SimpleSubscriptionSupport();
        SubscriptionInterceptor subscriptionInterceptor = new SubscriptionInterceptor(support);

        NostrWebSocketHandlerDispatcher sut = new NostrWebSocketHandlerDispatcher(new NostrRequestReader(100, 1000),
                new NostrRequestHandlerExecutionChain(List.of(subscriptionInterceptor)), handler,
                List.of(), List.of(subscriptionInterceptor), List.of(subscriptionInterceptor));

        sut.handleMessage(session, new TextMessage("[\"REQ\",\"sub\",{\"kinds\":[1]}]"));
        assertThat(countMatching(support), is(1L));

        sut.handleMessage(session, new TextMessage("[\"REQ\",\"sub\",{\"ids\":[\"XYZ\"]}]"));
        assertThat(sent, hasItem(org.hamcrest.Matchers.startsWith("[\"CLOSED\",\"sub\",\"invalid:")));
        assertThat(countMatching(support), is(0L));
    }

    /**
     * NIP-01: a REQ with the id of an existing subscription replaces it - a REQ refused by an interceptor must not
     * leave the former subscription active.
     */
    @Test
    void itShouldRemoveFormerSubscriptionOnRefusedReqWithSameId() throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        captureSentMessages(session);

        NostrWebSocketHandler handler = mock(NostrWebSocketHandler.class);

        SimpleSubscriptionSupport support = new SimpleSubscriptionSupport();
        SubscriptionInterceptor subscriptionInterceptor = new SubscriptionInterceptor(support);
        RequestHandlerInterceptor refusingInterceptor = new RequestHandlerInterceptor() {
            @Override
            public boolean preHandle(NostrRequestContext context, Request request) {
                if (request.getReq().getFilters(0).getKinds().getValuesList().contains(2)) {
                    context.add(closed(request.getReq().getId(), "restricted: Test"));
                    return false;
                }
                return true;
            }
        };

        NostrWebSocketHandlerDispatcher sut = new NostrWebSocketHandlerDispatcher(new NostrRequestReader(100, 1000),
                new NostrRequestHandlerExecutionChain(List.of(refusingInterceptor, subscriptionInterceptor)), handler,
                List.of(), List.of(subscriptionInterceptor), List.of(subscriptionInterceptor));

        sut.handleMessage(session, new TextMessage("[\"REQ\",\"sub\",{\"kinds\":[1]}]"));
        assertThat(countMatching(support), is(1L));

        sut.handleMessage(session, new TextMessage("[\"REQ\",\"sub\",{\"kinds\":[2]}]"));
        assertThat(countMatching(support), is(0L));
    }

    @Test
    void itShouldAssembleFragmentedMessages() throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getAttributes()).thenReturn(new java.util.HashMap<>());
        captureSentMessages(session);

        List<ReqRequest> requests = new ArrayList<>();
        NostrWebSocketHandler handler = mock(NostrWebSocketHandler.class);
        doAnswer(invocation -> {
            requests.add(invocation.getArgument(1));
            return null;
        }).when(handler).handleReqMessage(any(), any());

        NostrWebSocketHandlerDispatcher sut = new NostrWebSocketHandlerDispatcher(
                new NostrRequestReader(100, 1000), new NostrRequestHandlerExecutionChain(List.of()), handler,
                List.of(), List.of(), List.of(), 100, null);

        sut.handleMessage(session, new TextMessage("[\"REQ\",\"su", false));
        sut.handleMessage(session, new TextMessage("b0\",{\"kinds\":", false));
        assertThat(requests, hasSize(0));
        sut.handleMessage(session, new TextMessage("[1]}]", true));

        assertThat(requests, hasSize(1));
        assertThat(requests.getFirst().getId(), is("sub0"));
        assertThat(requests.getFirst().getFilters(0).getKinds().getValues(0), is(1));
    }

    @Test
    void itShouldRefuseTooLargeEventMessageWithOk() throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getAttributes()).thenReturn(new java.util.HashMap<>());
        List<String> sent = captureSentMessages(session);

        NostrWebSocketHandler handler = mock(NostrWebSocketHandler.class);
        org.tbk.nostr.relay.handler.DefaultParseErrorHandler parseErrorHandler = new org.tbk.nostr.relay.handler.DefaultParseErrorHandler();
        doAnswer(invocation -> {
            parseErrorHandler.handleParseError(invocation.getArgument(0), invocation.getArgument(1), invocation.getArgument(2));
            return null;
        }).when(handler).handleParseError(any(), any(), any());

        NostrWebSocketHandlerDispatcher sut = new NostrWebSocketHandlerDispatcher(
                new NostrRequestReader(100, 1000), new NostrRequestHandlerExecutionChain(List.of()), handler,
                List.of(), List.of(), List.of(), 1_000, null);

        Event event = MoreEvents.createFinalizedTextNote(SimpleSigner.random(), "x".repeat(2_000));
        String message = "[\"EVENT\",%s]".formatted(org.tbk.nostr.proto.json.JsonWriter.toJson(event));
        sut.handleMessage(session, new TextMessage(message.substring(0, 500), false));
        sut.handleMessage(session, new TextMessage(message.substring(500), true));

        verify(handler, never()).handleEventMessage(any(), any());
        assertThat(sent, hasSize(1));
        assertThat(sent.getFirst(), is("[\"OK\",\"%s\",false,\"invalid: Message is too large. Maximum length is 1000, got %d.\"]"
                .formatted(java.util.HexFormat.of().formatHex(event.getId().toByteArray()), message.length())));

        // the session is still usable
        sut.handleMessage(session, new TextMessage("[\"REQ\",\"sub0\",{}]"));
        verify(handler).handleReqMessage(any(), any());
    }

    // messages of types that are not supported (e.g. NIP-77) must be answered, e.g. with a NOTICE
    @Test
    void itShouldPassMessagesOfUnknownTypeToTheHandler() throws Exception {
        WebSocketSession session = mock(WebSocketSession.class);
        captureSentMessages(session);

        NostrWebSocketHandler handler = mock(NostrWebSocketHandler.class);
        NostrWebSocketHandlerDispatcher sut = new NostrWebSocketHandlerDispatcher(new NostrRequestReader(100, 1000),
                new NostrRequestHandlerExecutionChain(List.of()), handler, List.of(), List.of(), List.of());

        sut.handleMessage(session, new TextMessage("[\"NEG-OPEN\",\"sub0\",{},\"6100\"]"));

        verify(handler).handleUnknownMessage(any(), argThat(it -> "NEG-OPEN".equals(it.getUnknown().getType())));
        verify(handler, never()).handleParseError(any(), any(), any());
    }
}
