package org.tbk.nostr.relay;

import com.google.protobuf.ByteString;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.handler.WebSocketSessionDecorator;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.proto.json.JsonWriter;
import org.tbk.nostr.relay.handler.ConnectionClosedHandler;
import org.tbk.nostr.relay.handler.ConnectionEstablishedHandler;
import org.tbk.nostr.relay.handler.RequestCompletedHandler;
import org.tbk.nostr.relay.request.NostrRequestReader;

import java.io.IOException;
import java.security.Principal;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;

import static java.util.Objects.requireNonNull;

@Slf4j
public class NostrWebSocketHandlerDispatcher extends TextWebSocketHandler {

    private static final String AUTHENTICATIONS_ATTRIBUTE = "nip42_auth";

    private static final String AUTHENTICATION_CHALLENGE_ATTRIBUTE = "nip42_challenge";

    private final NostrRequestReader requestReader;

    private final NostrRequestHandlerExecutionChain executionChain;

    private final NostrWebSocketHandler handler;

    private final List<ConnectionEstablishedHandler> connectionEstablishedHandler;

    private final List<ConnectionClosedHandler> connectionClosedHandler;

    private final List<RequestCompletedHandler> requestCompletedHandler;

    public NostrWebSocketHandlerDispatcher(NostrRequestReader requestReader,
                                           NostrRequestHandlerExecutionChain executionChain,
                                           NostrWebSocketHandler handler,
                                           List<ConnectionEstablishedHandler> connectionEstablishedHandler,
                                           List<ConnectionClosedHandler> connectionClosedHandler,
                                           List<RequestCompletedHandler> requestCompletedHandler) {
        this.requestReader = requireNonNull(requestReader);
        this.executionChain = requireNonNull(executionChain);
        this.handler = requireNonNull(handler);
        this.connectionEstablishedHandler = Collections.unmodifiableList(requireNonNull(connectionEstablishedHandler));
        this.connectionClosedHandler = Collections.unmodifiableList(requireNonNull(connectionClosedHandler));
        this.requestCompletedHandler = Collections.unmodifiableList(requireNonNull(requestCompletedHandler));
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        if (log.isTraceEnabled()) {
            log.trace("WebSocket connection established: {}", session.getId());
        }

        WebSocketSessionWrapper sessionWrapper = new WebSocketSessionWrapper(session);

        for (ConnectionEstablishedHandler ceh : this.connectionEstablishedHandler) {
            ceh.afterConnectionEstablished(sessionWrapper);
        }

        sessionWrapper.tryFlushMessageBuffer();
    }

    @Override
    protected final void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
        WebSocketSessionWrapper sessionWrapper = new WebSocketSessionWrapper(session);

        NostrRequestContextImpl context = new NostrRequestContextImpl(sessionWrapper);

        Request request = null;
        try {
            request = requestReader.read(message.getPayload());
        } catch (Exception e) {
            handler.handleParseError(context, message, e);
        }

        if (request != null) {
            try {
                if (executionChain.applyPreHandle(context, request)) {
                    executionChain.applyHandle(context, request, handler);
                    executionChain.applyPostHandle(context, request);
                }
            } catch (Exception e) {
                log.warn("Unhandled error while handling {} message: {}", request.getKindCase(), e.getMessage());
                errorResponse(context, request).ifPresent(context::add);
            }
        }

        for (RequestCompletedHandler rch : this.requestCompletedHandler) {
            try {
                rch.afterRequestCompleted(context);
            } catch (Exception e) {
                log.warn("Unhandled error after handling message: {}", e.getMessage());
            }
        }

        sessionWrapper.tryFlushMessageBuffer();
    }

    /**
     * NIP-01: "OK messages MUST be sent in response to EVENT messages" and "CLOSED messages MUST be sent in response
     * to a REQ when the relay refuses to fulfill it". The same applies to AUTH (NIP-42) and COUNT (NIP-45) messages.
     */
    private static Optional<Response> errorResponse(NostrRequestContextImpl context, Request request) {
        String message = "error: Internal error.";
        // a response that has already been added must not be contradicted, e.g. an OK message for an event that
        // has been stored successfully before a subsequent interceptor failed
        return switch (request.getKindCase()) {
            case EVENT -> context.hasOkResponse(request.getEvent().getEvent().getId())
                    ? Optional.empty()
                    : Optional.of(okErrorResponse(request.getEvent().getEvent(), message));
            case AUTH -> context.hasOkResponse(request.getAuth().getEvent().getId())
                    ? Optional.empty()
                    : Optional.of(okErrorResponse(request.getAuth().getEvent(), message));
            // ends the subscription, even if EOSE has already been sent
            case REQ -> context.isSubscriptionClosed(request.getReq().getId())
                    ? Optional.empty()
                    : Optional.of(closedResponse(request.getReq().getId(), message));
            case COUNT -> context.isSubscriptionClosed(request.getCount().getId())
                          || context.hasCountResponse(request.getCount().getId())
                    ? Optional.empty()
                    : Optional.of(closedResponse(request.getCount().getId(), message));
            case CLOSE, KIND_NOT_SET -> Optional.of(Response.newBuilder()
                    .setNotice(NoticeResponse.newBuilder().setMessage(message).build())
                    .build());
        };
    }

    private static Response okErrorResponse(Event event, String message) {
        return Response.newBuilder()
                .setOk(OkResponse.newBuilder()
                        .setEventId(event.getId())
                        .setSuccess(false)
                        .setMessage(message)
                        .build())
                .build();
    }

    private static Response closedResponse(String subscriptionId, String message) {
        return Response.newBuilder()
                .setClosed(ClosedResponse.newBuilder()
                        .setSubscriptionId(subscriptionId)
                        .setMessage(message)
                        .build())
                .build();
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) throws Exception {
        if (log.isTraceEnabled()) {
            log.trace("WebSocket connection closed ({}): {}", status.getCode(), session.getId());
        }

        WebSocketSessionWrapper sessionWrapper = new WebSocketSessionWrapper(session);
        // messages cannot be sent anymore
        sessionWrapper.discardMessageBuffer();
        for (ConnectionClosedHandler cch : this.connectionClosedHandler) {
            cch.afterConnectionClosed(sessionWrapper, status);
        }
    }

    private static class NostrRequestContextImpl implements NostrRequestContext {

        private final NostrWebSocketSession session;

        private final Set<String> closedSubscriptionIds = new LinkedHashSet<>();

        private final Set<String> countSubscriptionIds = new HashSet<>();

        private final Set<ByteString> okEventIds = new HashSet<>();

        private Event event;

        NostrRequestContextImpl(NostrWebSocketSession session) {
            this.session = requireNonNull(session);
        }

        @Override
        public NostrWebSocketSession getSession() {
            return this.session;
        }

        @Override
        public boolean add(Response response) {
            switch (response.getKindCase()) {
                case CLOSED -> closedSubscriptionIds.add(response.getClosed().getSubscriptionId());
                case COUNT -> countSubscriptionIds.add(response.getCount().getSubscriptionId());
                case OK -> okEventIds.add(response.getOk().getEventId());
                default -> {
                    // empty on purpose
                }
            }
            return this.session.queueResponse(response);
        }

        @Override
        public Set<String> getClosedSubscriptionIds() {
            return Collections.unmodifiableSet(closedSubscriptionIds);
        }

        boolean hasOkResponse(ByteString eventId) {
            return okEventIds.contains(eventId);
        }

        boolean hasCountResponse(String subscriptionId) {
            return countSubscriptionIds.contains(subscriptionId);
        }

        @Override
        public void setHandledEvent(Event event) {
            this.event = event;
        }

        @Override
        public Optional<Event> getHandledEvent() {
            return Optional.ofNullable(event);
        }

        @Override
        public List<Principal> getAuthentications() {
            return getSession().getAuthentications();
        }

        @Override
        public void addAuthentication(Principal principal) {
            getSession().addAuthentication(principal);
        }

        @Override
        public void clearAuthentication() {
            getSession().clearAuthentication();
        }

        @Override
        public Optional<String> getAuthenticationChallenge() {
            return getSession().getAuthenticationChallenge();
        }

        @Override
        public void setAuthenticationChallenge(String challenge) {
            getSession().setAuthenticationChallenge(challenge);
        }
    }

    /**
     * A wrapper is created per message (and connection event). All messages are sent via the {@link SessionSender} of
     * the session (shared by all its wrappers):
     * <ul>
     *     <li>Responses to the message being handled ({@link #queueResponse}) are buffered till the message has been
     *     handled completely (e.g. an {@code OK} must only be sent after all interceptors have been invoked). Large
     *     responses (e.g. many stored events of a {@code REQ}) are passed on early in batches: the handling thread
     *     waits while the client is not able to keep up, i.e. the memory needed is bounded.</li>
     *     <li>Messages on behalf of others ({@link #sendResponseImmediately}, e.g. live events) are enqueued without
     *     waiting.</li>
     * </ul>
     * {@link #tryFlushMessageBuffer} passes on all buffered responses and waits till all enqueued messages have been sent.
     */
    // visible for testing
    static class WebSocketSessionWrapper extends WebSocketSessionDecorator implements NostrWebSocketSession {

        private final SessionId sessionId;

        // visible for testing
        static final int BUFFER_FLUSH_THRESHOLD = 64 * 1024;

        private final SessionSender sender;

        private final List<TextMessage> buffer = new ArrayList<>();

        private long bufferedSize;

        public WebSocketSessionWrapper(WebSocketSession session) {
            this(session, SessionSender.of(session));
        }

        // visible for testing
        WebSocketSessionWrapper(WebSocketSession session, SessionSender sender) {
            super(session);
            this.sessionId = new SessionId(session.getId());
            this.sender = requireNonNull(sender);
        }

        @Override
        public SessionId getSessionId() {
            return this.sessionId;
        }

        @Override
        public void sendMessage(WebSocketMessage<?> message) throws IOException {
            if (!(message instanceof TextMessage textMessage)) {
                throw new IllegalArgumentException("Only text messages are supported");
            }
            sender.enqueue(textMessage, true);
        }

        @Override
        public boolean queueResponse(Response response) {
            TextMessage message = new TextMessage(JsonWriter.toJson(response));
            buffer.add(message);
            bufferedSize += message.getPayload().length();
            if (bufferedSize >= BUFFER_FLUSH_THRESHOLD) {
                return passOnBuffer();
            }
            return true;
        }

        private boolean passOnBuffer() {
            boolean result = true;
            for (TextMessage message : buffer) {
                result &= sender.enqueueAsOwner(message);
            }
            buffer.clear();
            bufferedSize = 0;
            return result;
        }

        @Override
        public void sendResponseImmediately(Response response) throws IOException {
            sender.enqueue(new TextMessage(JsonWriter.toJson(response)), false);
        }

        @Override
        public List<Principal> getAuthentications() {
            Object authentications = getAttributes().get(AUTHENTICATIONS_ATTRIBUTE);
            if (authentications instanceof List<?> list) {
                return list.stream().map(Principal.class::cast).toList();
            }
            return List.of();
        }

        @Override
        public void addAuthentication(Principal principal) {
            requireNonNull(principal);
            Object authentications = getAttributes().computeIfAbsent(AUTHENTICATIONS_ATTRIBUTE, k -> new CopyOnWriteArrayList<Principal>());
            @SuppressWarnings("unchecked")
            List<Principal> list = (List<Principal>) authentications;
            // re-authenticating a principal replaces its former authentication
            list.removeIf(it -> it.getName().equals(principal.getName()));
            list.add(principal);
        }

        @Override
        public void clearAuthentication() {
            getAttributes().remove(AUTHENTICATIONS_ATTRIBUTE);
        }

        @Override
        public Optional<String> getAuthenticationChallenge() {
            return Optional.ofNullable(getAttributes().get(AUTHENTICATION_CHALLENGE_ATTRIBUTE)).map(String::valueOf);
        }

        @Override
        public void setAuthenticationChallenge(String challenge) {
            if (challenge == null) {
                getAttributes().remove(AUTHENTICATION_CHALLENGE_ATTRIBUTE);
            } else {
                getAttributes().put(AUTHENTICATION_CHALLENGE_ATTRIBUTE, challenge);
            }
        }

        void tryFlushMessageBuffer() {
            passOnBuffer();
            if (!sender.flush() && log.isDebugEnabled()) {
                log.debug("Not all messages have been sent, as the session is closed: {}", this.getId());
            }
        }

        void discardMessageBuffer() {
            buffer.clear();
            bufferedSize = 0;
            sender.discard();
        }

        @Override
        public void close() throws IOException {
            this.close(CloseStatus.NORMAL);
        }

        @Override
        public void close(CloseStatus status) throws IOException {
            // sends all buffered messages first
            passOnBuffer();
            sender.close(status);
        }
    }
}
