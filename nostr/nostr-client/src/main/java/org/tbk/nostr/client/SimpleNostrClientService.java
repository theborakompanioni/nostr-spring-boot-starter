package org.tbk.nostr.client;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.util.concurrent.AbstractScheduledService;
import com.google.common.util.concurrent.MoreExecutors;
import com.google.common.util.concurrent.ThreadFactoryBuilder;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.socket.*;
import org.springframework.web.socket.client.WebSocketClient;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.base.SubscriptionId;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.proto.json.JsonReader;
import org.tbk.nostr.proto.json.JsonWriter;
import org.tbk.nostr.util.MoreEvents;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

import java.io.IOException;
import java.time.Duration;
import java.util.Collections;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.*;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkState;
import static java.util.Objects.requireNonNull;

@Slf4j
public class SimpleNostrClientService extends AbstractScheduledService implements NostrClientService {
    private static final Duration defaultSocketTimeout = Duration.ofSeconds(60);

    // of texts in log messages that might contain parts of the messages of the relay
    private static final int maxLoggedLength = 256;

    private final static Duration defaultHeartbeatInterval = Duration.ofSeconds(30);

    /**
     * The default number of responses buffered per consumer, see {@link Builder#bufferSize(int)}.
     */
    public static final int defaultBufferSize = 4096;

    private final String serviceId = Integer.toHexString(System.identityHashCode(this));

    // sends all messages and reconnects, one after another: keeps them in order (e.g. a CLOSE before the REQ of a new
    // subscription with the same id) and off the thread reading from the websocket
    private final ScheduledExecutorService connectionExecutor = newConnectionExecutor(serviceId);

    private final RelayUri relayUri;

    private final WebSocketClient client;

    private final OnCloseHandler onCloseHandler;

    private final ResponseRouter router;

    private final TextWebSocketHandler textWebSocketHandler;

    private final Map<SubscriptionId, SubscriptionContext> subscriptions;

    private final Scheduler heartbeatScheduler;

    private volatile WebSocketSession session;

    // the id of the session that is fully set up (connected and resubscribed): only losing it is a lost connection.
    // A session closed while being set up fails the attempt instead, a session closed by this client is not lost.
    private String establishedSessionId;

    private final Object establishedSessionLock = new Object();

    // see openSubscription
    private final Object subscriptionLock = new Object();

    // completes when the client is being stopped
    private final Sinks.Empty<Void> stopping = Sinks.empty();

    // responses and results are emitted on it: code of the caller must never run on the connection thread
    private final reactor.core.scheduler.Scheduler deliveryScheduler;

    // one per subscription: equality is identity, as the same REQ can be subscribed (and replaced) several times
    private static final class SubscriptionContext {
        private final ReqRequest reqRequest;

        private final SubscribeOptions options;

        // whether its REQ has been sent: only accessed by the connection thread
        private boolean requested;

        // whether it replaced a subscription with the same id: guarded by subscriptionLock
        private boolean replacing;

        private SubscriptionContext(@NonNull ReqRequest reqRequest, @NonNull SubscribeOptions options) {
            this.reqRequest = reqRequest;
            this.options = options;
        }
    }

    public static Builder builder(RelayUri relayUri) {
        return new Builder(relayUri);
    }

    public SimpleNostrClientService(RelayUri relayUri) {
        this(builder(relayUri));
    }

    public SimpleNostrClientService(RelayUri relayUri,
                                    WebSocketClient webSocketClient) {
        this(builder(relayUri)
                .webSocketClient(webSocketClient));
    }

    public SimpleNostrClientService(RelayUri relayUri,
                                    WebSocketClient webSocketClient,
                                    Duration heartbeatInterval) {
        this(builder(relayUri)
                .webSocketClient(webSocketClient)
                .heartbeatInterval(heartbeatInterval));
    }

    public SimpleNostrClientService(RelayUri relayUri,
                                    WebSocketClient webSocketClient,
                                    Duration heartbeatInterval,
                                    OnCloseHandler onCloseHandler) {
        this(builder(relayUri)
                .webSocketClient(webSocketClient)
                .heartbeatInterval(heartbeatInterval)
                .onCloseHandler(onCloseHandler));
    }

    private SimpleNostrClientService(Builder builder) {
        this.relayUri = builder.relayUri;
        this.client = builder.webSocketClient != null ? builder.webSocketClient : new StandardWebSocketClient();
        this.onCloseHandler = builder.onCloseHandler;

        this.heartbeatScheduler = Scheduler.newFixedDelaySchedule(builder.heartbeatInterval, builder.heartbeatInterval);

        this.deliveryScheduler = builder.deliveryScheduler;
        this.router = new ResponseRouter(builder.deliveryScheduler, builder.bufferSize, this::onSubscriptionOverflow);
        this.textWebSocketHandler = new ResponseWebSocketHandler(this::onResponse, this::onConnectionClosed);
        this.subscriptions = new ConcurrentHashMap<>();
    }

    @Override
    public RelayUri getRelayUri() {
        return this.relayUri;
    }

    @Override
    public Flux<Response> subscribe(ReqRequest req, SubscribeOptions options) {
        checkOpenSession();

        SubscriptionId subscriptionId = SubscriptionId.of(req.getId());

        return Flux.defer(() -> {
            SubscriptionContext ctx = new SubscriptionContext(req, options);
            return router.listen(subscriptionId, ctx)
                    .doOnSubscribe(s -> openSubscription(subscriptionId, ctx))
                    // the consumer is not interested anymore, e.g. after taking the events it needed
                    .doOnCancel(() -> endSubscription(subscriptionId, ctx));
        });
    }

    @Override
    public Flux<Event> subscribeToEvents(ReqRequest req, SubscribeOptions options) {
        checkOpenSession();

        return events(this.subscribe(req, options));
    }

    @Override
    public Flux<Event> attachToEvents(SubscriptionId id) {
        return events(attachTo(id));
    }

    /**
     * The events with a valid signature; a subscription closed by the relay ends with the reason of the relay.
     */
    private static Flux<Event> events(Flux<Response> responses) {
        return responses.handle((response, sink) -> {
            switch (response.getKindCase()) {
                case EVENT -> {
                    Event event = response.getEvent().getEvent();
                    if (MoreEvents.hasValidSignature(event)) {
                        sink.next(event);
                    }
                }
                case CLOSED -> sink.error(SubscriptionClosedException.of(response.getClosed()));
                default -> {
                }
            }
        });
    }

    /**
     * Returns the responses of the given subscription (EVENT, EOSE, CLOSED, COUNT). Completes when the subscription
     * is closed by the relay (CLOSED), by this client, or on EOSE if the subscription has been opened with
     * {@link SubscribeOptions#isCloseOnEndOfStream()}.
     */
    @Override
    public Flux<Response> attachTo(SubscriptionId id) {
        checkOpenSession();

        return router.listen(id);
    }

    /**
     * Returns all responses of the relay.
     */
    @Override
    public Flux<Response> attach() {
        checkOpenSession();

        return router.listen();
    }

    @Override
    public Mono<Void> close(SubscriptionId id) {
        return Mono.defer(() -> {
            SubscriptionContext ctx;
            CompletableFuture<Void> sent;
            synchronized (subscriptionLock) {
                ctx = subscriptions.remove(id);
                sent = queue(closeRequest(id));
            }
            router.completeExceptOtherOwners(id, ctx);
            return Mono.fromFuture(sent, true).publishOn(deliveryScheduler);
        });
    }

    @Override
    public Mono<OkResponse> send(Event event) {
        return sendAndAwaitOk(event, Request.newBuilder()
                .setEvent(EventRequest.newBuilder()
                        .setEvent(event)
                        .build())
                .build());
    }

    @Override
    public Mono<OkResponse> auth(Event event) {
        return sendAndAwaitOk(event, Request.newBuilder()
                .setAuth(AuthRequest.newBuilder()
                        .setEvent(event)
                        .build())
                .build());
    }

    @Override
    public Mono<CountResult> count(CountRequest request) {
        checkOpenSession();

        SubscriptionId queryId = SubscriptionId.of(request.getId());
        Mono<Response> sendRequest = sendInOrder(Request.newBuilder()
                .setCount(request)
                .build()).then(Mono.empty());

        // the consumer is registered (subscribed first) before the request is sent, so that the count cannot be missed
        return Flux.defer(() -> router.listen(queryId, new Object()))
                .mergeWith(sendRequest)
                .<CountResult>handle((response, sink) -> {
                    switch (response.getKindCase()) {
                        case COUNT -> sink.next(response.getCount().getResult());
                        case CLOSED -> sink.error(SubscriptionClosedException.of(response.getClosed()));
                        default -> {
                        }
                    }
                })
                .next();
    }

    @Override
    public boolean isConnected() {
        return this.session != null && this.session.isOpen();
    }

    @Override
    public Mono<Boolean> reconnect(Duration delay) {
        if (connectionExecutor.isShutdown()) {
            return Mono.just(false);
        }

        Mono<Boolean> attempt = Mono.fromCallable(() -> {
            if (connectionExecutor.isShutdown()) {
                return false;
            }

            State serviceState = this.state();
            if (serviceState != State.RUNNING) {
                log.warn("Not reconnecting as service is in state {}", serviceState);
                return false;
            }

            closeSession();
            openSession();
            resubscribe();
            establishSession();

            return true;
        }).delaySubscription(delay, Schedulers.fromExecutor(connectionExecutor));

        // a pending attempt is dropped when the client stops
        return Mono.firstWithSignal(attempt, stopping.asMono().then(Mono.just(false)))
                .publishOn(deliveryScheduler);
    }

    @Override
    protected Scheduler scheduler() {
        return this.heartbeatScheduler;
    }

    @Override
    protected void runOneIteration() {
        if (session != null && session.isOpen()) {
            log.trace("Sending ping to {}", session.getRemoteAddress());
            try {
                this.session.sendMessage(new PingMessage());
            } catch (IOException e) {
                log.warn("Error while sending ping message: {}", e.getMessage());
            }
        }
    }

    @Override
    protected void startUp() throws ExecutionException, InterruptedException, TimeoutException {
        openSession();
        establishSession();
    }

    @Override
    protected void shutDown() {
        stopping.tryEmitEmpty();

        // on the connection thread: after a reconnect in progress (attempts starting afterwards see the client
        // stopping) and after the messages queued so far, so that no connection is left open
        try {
            connectionExecutor.submit(() -> {
                log.info("Closing {} subscriptions on relay {}", this.subscriptions.size(), this.relayUri.getUri());
                closeSubscriptions();
                closeSession();
            }).get(2 * defaultSocketTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Interrupted while closing the connection to relay {}", this.relayUri.getUri());
        } catch (ExecutionException | TimeoutException e) {
            log.warn("Error while closing the connection to relay {}: {}", this.relayUri.getUri(), e.getMessage());
        }

        router.completeAll();

        boolean success = MoreExecutors.shutdownAndAwaitTermination(this.connectionExecutor, Duration.ofSeconds(60));
        if (!success) {
            log.warn("Could not cleanly shutdown connection executor");
        }
    }

    /**
     * The text might contain parts of the message of the relay: line breaks are escaped (no forged log lines) and
     * the length is limited.
     */
    private static ScheduledExecutorService newConnectionExecutor(String serviceId) {
        ScheduledThreadPoolExecutor executor = new ScheduledThreadPoolExecutor(1, new ThreadFactoryBuilder()
                .setNameFormat("nostr-connection-" + serviceId + "-%d")
                .setDaemon(false)
                .build());
        // a pending (delayed) reconnect must not hold up stopping the client
        executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
        executor.setRemoveOnCancelPolicy(true);
        return executor;
    }

    @VisibleForTesting
    OnCloseHandler getOnCloseHandler() {
        return this.onCloseHandler;
    }

    @VisibleForTesting
    static String loggable(String text) {
        if (text == null) {
            return "";
        }
        String escaped = text.replace("\r", "\\r").replace("\n", "\\n");
        return escaped.length() <= maxLoggedLength ? escaped : escaped.substring(0, maxLoggedLength) + "...";
    }

    private void checkOpenSession() {
        checkState(this.session != null && this.session.isOpen(), "Session must be open");
    }

    private Mono<OkResponse> sendAndAwaitOk(Event event, Request request) {
        // the consumer of the OK is registered (subscribed first) before the request is sent, so that the OK cannot be
        // missed; a failure ends this consumer only
        return router.listenForOk(event.getId())
                .mergeWith(sendInOrder(request).then(Mono.empty()))
                .next();
    }

    /**
     * Sends the request on subscription by the connection thread, i.e. in the order requests are issued (e.g. an
     * {@code EVENT} after the {@code REQ} of a subscription opened before), without blocking the caller. The request is
     * sent even if the consumer cancels in the meantime.
     */
    private Mono<Void> sendInOrder(Request request) {
        return Mono.defer(() -> Mono.fromFuture(queue(request), true))
                .publishOn(deliveryScheduler);
    }

    /**
     * Queues the request to be sent by the connection thread.
     */
    private CompletableFuture<Void> queue(Request request) {
        return queue(() -> send(request));
    }

    private CompletableFuture<Void> queue(Runnable task) {
        try {
            return CompletableFuture.runAsync(task, connectionExecutor);
        } catch (RejectedExecutionException e) {
            return CompletableFuture.failedFuture(new IllegalStateException("Client has been stopped", e));
        }
    }

    // invoked on the thread reading from the websocket: must not block
    private void onResponse(Response response) {
        Optional<SubscriptionId> subscriptionId = MoreResponses.subscriptionId(response);
        // the relay ended the subscription (removed before it is routed: it does not expect a CLOSE message)
        SubscriptionContext closed = response.hasClosed() ? subscriptionId.map(this::onClosedByRelay).orElse(null) : null;

        router.route(response);

        subscriptionId.ifPresent(id -> {
            switch (response.getKindCase()) {
                case CLOSED -> router.completeExceptOtherOwners(id, closed);
                case EOSE -> {
                    SubscriptionContext ctx = subscriptions.get(id);
                    if (ctx != null && ctx.options.isCloseOnEndOfStream()) {
                        endSubscription(id, ctx);
                    }
                }
                default -> {
                }
            }
        });
    }

    /**
     * The relay does not expect a CLOSE for a subscription it closed. But if the subscription replaced another one
     * with the same id, the CLOSED might be meant for the replaced one, received by the relay before the REQ of the
     * replacing one: a CLOSE (queued after that REQ) makes sure the relay does not keep a subscription open that is no
     * longer tracked. It is harmless if the relay has closed it already.
     */
    private SubscriptionContext onClosedByRelay(SubscriptionId id) {
        synchronized (subscriptionLock) {
            SubscriptionContext closed = subscriptions.remove(id);
            if (closed != null && closed.replacing) {
                queue(closeRequest(id)).exceptionally(e -> {
                    log.warn("Error while closing subscription {}: {}", id.getId(), unwrap(e).getMessage());
                    return null;
                });
            }
            return closed;
        }
    }

    private void onSubscriptionOverflow(SubscriptionId id) {
        // only subscriptions this client has open are closed on the relay
        SubscriptionContext ctx = subscriptions.get(id);
        if (ctx != null) {
            log.warn("Closing subscription {}: a consumer is too slow", id.getId());
            endSubscription(id, ctx);
        }
    }

    /*
     * Registering and removing a subscription is atomic with queueing its REQ and CLOSE (subscriptionLock): the relay
     * receives them in the order of the changes. Consumers are completed outside the lock (they might run code of the
     * caller), only the ones of the affected subscription: a subscription with the same id opened concurrently, whose
     * consumer is registered before the subscription itself, is not affected.
     */

    /**
     * Registers the subscription and sends its REQ afterwards: never blocks. A subscription with the same id is
     * replaced (NIP-01): its consumers are completed, the REQ replaces it on the relay.
     */
    private void openSubscription(SubscriptionId id, SubscriptionContext ctx) {
        SubscriptionContext replaced;
        synchronized (subscriptionLock) {
            replaced = subscriptions.put(id, ctx);
            ctx.replacing = replaced != null;
            queue(() -> {
                ctx.requested = true;
                send(Request.newBuilder()
                        .setReq(ctx.reqRequest)
                        .build());
            }).exceptionally(e -> {
                if (subscriptions.remove(id, ctx)) {
                    router.errorExceptOtherOwners(id, ctx, unwrap(e));
                }
                return null;
            });
        }
        if (replaced != null) {
            router.completeExceptOtherOwners(id, replaced);
        }
    }

    /**
     * Completes the consumers of the subscription immediately and closes it on the relay afterwards (i.e. after its
     * REQ has been sent): never blocks. Does nothing if the subscription has already ended or has been replaced.
     */
    private void endSubscription(SubscriptionId id, SubscriptionContext ctx) {
        synchronized (subscriptionLock) {
            if (!subscriptions.remove(id, ctx)) {
                return;
            }
            queue(closeRequest(id)).exceptionally(e -> {
                log.warn("Error while closing subscription {}: {}", id.getId(), unwrap(e).getMessage());
                return null;
            });
        }
        router.completeExceptOtherOwners(id, ctx);
    }

    private static Throwable unwrap(Throwable e) {
        return e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
    }

    /**
     * Marks the current session as fully set up, i.e. losing it from now on is a lost connection.
     *
     * @throws IllegalStateException if the session has been closed in the meantime: the attempt failed
     */
    private void establishSession() {
        synchronized (establishedSessionLock) {
            if (!this.session.isOpen()) {
                throw new IllegalStateException("Connection to relay %s has been closed while connecting"
                        .formatted(relayUri.getUri()));
            }
            this.establishedSessionId = this.session.getId();
        }
    }

    private void onConnectionClosed(WebSocketSession closedSession, CloseStatus closeStatus) {
        synchronized (establishedSessionLock) {
            if (!closedSession.getId().equals(establishedSessionId)) {
                log.trace("Not calling OnCloseHandler: the session is being set up or has been closed by this client");
                return;
            }
            this.establishedSessionId = null;
        }

        State serviceState = this.state();
        if (serviceState != State.RUNNING) {
            log.trace("Not calling OnCloseHandler as service is in state {}", serviceState);
            return;
        }

        this.onCloseHandler.doOnClose(this, closeStatus);
    }

    private void sendClose(SubscriptionId id) {
        this.send(closeRequest(id));
    }

    private static Request closeRequest(SubscriptionId id) {
        return Request.newBuilder()
                .setClose(CloseRequest.newBuilder()
                        .setId(id.getId())
                        .build())
                .build();
    }

    private void send(Request request) {
        checkOpenSession();

        try {
            TextMessage message = new TextMessage(JsonWriter.toJson(request));
            log.debug("Sending {}", message.getPayload());
            this.session.sendMessage(message);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    // invoked on the connection thread: subscriptions whose REQ is still queued send it on the new session anyway
    private void resubscribe() {
        for (SubscriptionContext ctx : this.subscriptions.values()) {
            if (ctx.requested) {
                this.send(Request.newBuilder()
                        .setReq(ctx.reqRequest)
                        .build());
            }
        }
    }

    private void openSession() throws InterruptedException, ExecutionException, TimeoutException {
        log.info("Trying to connect to relay {}", relayUri.getUri());

        if (this.session != null && this.session.isOpen()) {
            throw new IllegalStateException("Session is already present");
        }

        WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
        this.session = client.execute(textWebSocketHandler, headers, relayUri.getUri())
                .thenApply(it -> new ConcurrentWebSocketSessionDecorator(it, (int) Duration.ofSeconds(60).toMillis(), 512 * 1024))
                .get(defaultSocketTimeout.toMillis(), TimeUnit.MILLISECONDS);

        log.info("Successfully connected to relay {}", relayUri.getUri());
    }

    private void closeSession() {
        if (this.session != null && this.session.isOpen()) {
            log.info("Closing session to relay {}", this.relayUri.getUri());

            synchronized (establishedSessionLock) {
                this.establishedSessionId = null;
            }
            try {
                this.session.close();
            } catch (Exception e) {
                log.warn("Error while closing session: {}", e.getMessage());
            }
        }
    }

    private void closeSubscriptions() {
        if (this.session != null) {
            if (this.session.isOpen()) {
                Set<SubscriptionId> subscriptionIds = Set.copyOf(subscriptions.keySet());
                for (SubscriptionId id : subscriptionIds) {
                    try {
                        this.sendClose(id);
                        subscriptions.remove(id);
                    } catch (Exception e) {
                        log.warn("Error while closing subscription {}: {}", id.getId(), e.getMessage());
                    }
                }
            }
        }
    }

    /**
     * Waits till the REQ and CLOSE messages issued so far have been sent.
     */
    @VisibleForTesting
    void awaitPendingRequests() {
        try {
            connectionExecutor.submit(() -> {
            }).get(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException(e);
        }
    }

    @VisibleForTesting
    WebSocketSession getSession() {
        return this.session;
    }

    @VisibleForTesting
    Map<SubscriptionId, SubscriptionContext> getSubscriptions() {
        return Collections.unmodifiableMap(this.subscriptions);
    }

    public static final class Builder {
        private final RelayUri relayUri;

        private WebSocketClient webSocketClient;

        private Duration heartbeatInterval = defaultHeartbeatInterval;

        // one per client: it keeps the backoff of the client
        private OnCloseHandler onCloseHandler = new ReconnectOnClose();

        private int bufferSize = defaultBufferSize;

        private reactor.core.scheduler.Scheduler deliveryScheduler = Schedulers.boundedElastic();

        private Builder(RelayUri relayUri) {
            this.relayUri = requireNonNull(relayUri);
        }

        /**
         * Defaults to a {@link StandardWebSocketClient}.
         */
        public Builder webSocketClient(WebSocketClient webSocketClient) {
            this.webSocketClient = requireNonNull(webSocketClient);
            return this;
        }

        public Builder heartbeatInterval(Duration heartbeatInterval) {
            checkArgument(heartbeatInterval.isPositive(), "heartbeatInterval must be positive");
            this.heartbeatInterval = heartbeatInterval;
            return this;
        }

        /**
         * Defaults to {@link ReconnectOnClose}.
         */
        public Builder onCloseHandler(OnCloseHandler onCloseHandler) {
            this.onCloseHandler = requireNonNull(onCloseHandler);
            return this;
        }

        /**
         * The number of responses buffered per consumer (defaults to {@link #defaultBufferSize}): a consumer that
         * falls further behind is terminated with a {@link SlowConsumerException} (and its subscription closed), so
         * that it cannot stall the connection for other consumers.
         */
        public Builder bufferSize(int bufferSize) {
            checkArgument(bufferSize > 0, "bufferSize must be positive");
            this.bufferSize = bufferSize;
            return this;
        }

        /**
         * The scheduler responses are delivered to consumers on, as well as the results of {@code close},
         * {@code reconnect} and failures of sending (defaults to {@link Schedulers#boundedElastic()}).
         * It must not run tasks on the calling thread (like {@link Schedulers#immediate()}): consumers would then run
         * on the thread reading from the websocket and could block the connection.
         *
         * <p>Every consumer keeps a worker of the scheduler while subscribed. With a limited number of threads (like
         * {@link Schedulers#boundedElastic()}: 10 times the number of CPU cores, shared with the rest of the
         * application), consumers beyond the limit share threads: a consumer that blocks (e.g. on a database write)
         * stalls the others on its thread, which then fall behind and are terminated with a
         * {@link SlowConsumerException}. Consumers should not block, or use a scheduler with a thread per task, e.g.
         * on virtual threads: {@code Schedulers.fromExecutorService(Executors.newVirtualThreadPerTaskExecutor())}.
         */
        public Builder deliveryScheduler(reactor.core.scheduler.Scheduler deliveryScheduler) {
            this.deliveryScheduler = requireNonNull(deliveryScheduler);
            return this;
        }

        public SimpleNostrClientService build() {
            return new SimpleNostrClientService(this);
        }
    }

    /**
     * Reads the responses of the relay and passes each one on as soon as it has been read.
     */
    @RequiredArgsConstructor
    private static class ResponseWebSocketHandler extends TextWebSocketHandler {
        @NonNull
        private final Consumer<Response> onResponse;

        @NonNull
        private final BiConsumer<WebSocketSession, CloseStatus> onConnectionClosed;

        // the session unreadable messages have been reported for: a relay must not be able to flood the log
        private volatile String warnedSessionId;

        private void onUnreadableMessage(WebSocketSession session, RuntimeException e) {
            String reason = loggable(e.getMessage());
            if (session.getId().equals(warnedSessionId)) {
                log.debug("Skipping unreadable message from {}: {}", session.getRemoteAddress(), reason);
            } else {
                warnedSessionId = session.getId();
                log.warn("Skipping unreadable message from {} (further ones of this connection are logged at debug "
                         + "level): {}", session.getRemoteAddress(), reason);
            }
        }

        @Override
        public void afterConnectionEstablished(WebSocketSession session) {
            log.debug("Connection established to {}: {}", session.getRemoteAddress(), session.getId());
        }

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            log.trace("handleTextMessage with {} bytes: '{}'", message.getPayloadLength(), message.getPayload());

            Response response;
            try {
                response = JsonReader.fromJson(message.getPayload(), Response.newBuilder());
            } catch (RuntimeException e) {
                // deliberately broad: whatever the reader throws must not end the connection
                onUnreadableMessage(session, e);
                return;
            }

            onResponse.accept(response);
        }

        @Override
        protected void handlePongMessage(WebSocketSession session, PongMessage message) {
            log.trace("handlePongMessage: {} bytes", message.getPayloadLength());
        }

        @Override
        public void handleTransportError(WebSocketSession session, Throwable t) {
            log.error("handleTransportError", t);
        }

        @Override
        public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
            log.debug("Connection closed to {}: {}", session.getRemoteAddress(), status);
            onConnectionClosed.accept(session, status);
        }
    }
}
