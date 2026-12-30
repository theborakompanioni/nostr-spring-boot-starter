package org.tbk.nostr.client;

import com.google.common.annotations.VisibleForTesting;
import com.google.common.util.concurrent.AbstractScheduledService;
import com.google.common.util.concurrent.MoreExecutors;
import com.google.common.util.concurrent.ThreadFactoryBuilder;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static com.google.common.base.Preconditions.checkArgument;
import static com.google.common.base.Preconditions.checkState;
import static java.util.Objects.requireNonNull;

/**
 * Client of a single relay. The websocket thread routes responses to per-consumer buffers and never blocks; one
 * connection thread sends all messages in order and reconnects; consumers and results run on the delivery scheduler.
 */
@Slf4j
public class SimpleNostrClientService extends AbstractScheduledService implements NostrClientService {
    // of texts in log messages that might contain parts of the messages of the relay
    private static final int maxLoggedLength = 256;

    private static final Duration defaultHeartbeatInterval = Duration.ofSeconds(30);

    /**
     * The default number of responses buffered per consumer, see {@link Builder#bufferSize(int)}.
     */
    public static final int defaultBufferSize = 4096;

    /**
     * The default time to wait for messages after a ping, see {@link Builder#heartbeatTimeout(Duration)}.
     */
    public static final Duration defaultHeartbeatTimeout = Duration.ofSeconds(20);

    /**
     * The default time opening a connection may take, see {@link Builder#connectTimeout(Duration)}.
     */
    public static final Duration defaultConnectTimeout = Duration.ofSeconds(60);


    /**
     * The default time stopping may take, see {@link Builder#shutdownTimeout(Duration)}.
     */
    public static final Duration defaultShutdownTimeout = Duration.ofSeconds(10);

    private final String serviceId = Integer.toHexString(System.identityHashCode(this));

    private final ScheduledExecutorService connectionExecutor = newConnectionExecutor(serviceId);

    private final RelayUri relayUri;

    private final WebSocketClient client;

    private final OnCloseHandler onCloseHandler;

    private final ResponseRouter router;

    private final TextWebSocketHandler textWebSocketHandler;

    private final Map<SubscriptionId, SubscriptionContext> subscriptions;

    private final Scheduler heartbeatScheduler;

    private volatile WebSocketSession session;

    // the session that is fully set up: only losing it is a lost connection
    private String establishedSessionId;

    private final Object establishedSessionLock = new Object();

    // guards changes of subscriptions together with queueing their REQ/CLOSE, so that the relay receives them in
    // order; consumers are completed outside of it
    private final Object subscriptionLock = new Object();

    private final Sinks.Empty<Void> stopping = Sinks.empty();

    private final Sinks.Empty<Void> stopped = Sinks.empty();

    // challenges as they arrive, and the ids of closed connections: to wait for the challenge of a connection
    private final Sinks.Many<Challenge> challenges = Sinks.many().multicast().directBestEffort();

    private final Sinks.Many<String> closedSessionIds = Sinks.many().multicast().directBestEffort();

    // null if disabled
    private final Duration heartbeatTimeout;

    private final Duration authChallengeTimeout;

    // when the latest message of the relay (or the connection) arrived, see System#nanoTime
    private volatile long lastReceivedNanos = System.nanoTime();

    // null if none
    private final Authenticator authenticator;

    // the latest AUTH challenge of the relay (NIP-42), null if none
    private volatile Challenge latestChallenge;

    private record Challenge(String sessionId, String value) {
    }

    // the authentication answering a challenge, shared by all requests refused meanwhile
    private final AtomicReference<Authentication> authentication = new AtomicReference<>();

    private record Authentication(Challenge challenge, Mono<Boolean> accepted) {
    }

    // why the client gave up, null if it has not
    private volatile Throwable giveUpCause;

    // requests awaiting their answer, in the order they have been issued: resent after a reconnect if written
    private final Queue<Unanswered> unanswered = new ConcurrentLinkedQueue<>();

    private static final class Unanswered {
        private final Request request;

        // the only connection it may be sent on, null for any
        private final String sessionId;

        // whether it has been written to a connection
        private volatile boolean written;

        // whether its consumer is gone: if held while the connection is lost, it is not sent anymore
        private volatile boolean abandoned;

        private Unanswered(Request request, String sessionId) {
            this.request = request;
            this.sessionId = sessionId;
        }
    }

    // requests issued while the connection is lost, in order, by request (guarded by itself): only held while running
    private final Map<Object, HeldRequest> heldRequests = new LinkedHashMap<>();

    private record HeldRequest(Request request, CompletableFuture<Void> sent, Unanswered unanswered) {
    }

    // the owner of the consumer of a count: counts are told apart from subscriptions with the same id
    private static final class CountOwner {
    }

    // whether a ping is waiting for the connection thread: at most one is queued
    private final AtomicBoolean pingQueued = new AtomicBoolean();

    // released when stopping is requested, also while starting
    private final CompletableFuture<Void> stopRequested = new CompletableFuture<>();

    private final reactor.core.scheduler.Scheduler deliveryScheduler;

    private final Duration shutdownTimeout;

    private final HttpHeaders handshakeHeaders;

    private final Duration connectTimeout;

    private final int connectAttempts;

    private final Duration connectRetryDelay;

    private final Duration connectRetryMaxDelay;

    // one per subscription: equality is identity, as the same REQ can be subscribed (and replaced) several times
    private static final class SubscriptionContext {
        private final ReqRequest reqRequest;

        private final SubscribeOptions options;

        // whether its REQ has been sent (connection thread only)
        private boolean requested;

        // whether it replaced a subscription with the same id on the current connection (guarded by subscriptionLock)
        private boolean replacing;

        // whether its REQ is sent once more after authenticating on this connection (guarded by subscriptionLock)
        private boolean authenticating;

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
        // one per client by default: it keeps the backoff of the client
        this.onCloseHandler = builder.onCloseHandler != null ? builder.onCloseHandler : new ReconnectOnClose();

        this.heartbeatScheduler = Scheduler.newFixedDelaySchedule(builder.heartbeatInterval, builder.heartbeatInterval);

        this.deliveryScheduler = builder.deliveryScheduler;
        this.shutdownTimeout = builder.shutdownTimeout;
        this.handshakeHeaders = builder.handshakeHeaders;
        this.connectTimeout = builder.connectTimeout;
        this.connectAttempts = builder.connectAttempts;
        this.connectRetryDelay = builder.connectRetryDelay;
        this.connectRetryMaxDelay = builder.connectRetryMaxDelay;
        this.router = new ResponseRouter(builder.deliveryScheduler, builder.bufferSize, this::onSubscriptionOverflow);
        this.heartbeatTimeout = builder.heartbeatTimeout;
        this.authChallengeTimeout = builder.authChallengeTimeout;
        this.authenticator = builder.authenticator;
        this.textWebSocketHandler = new ResponseWebSocketHandler(this::onResponse, this::onConnectionClosed,
                () -> this.lastReceivedNanos = System.nanoTime(),
                this::onChallenge);
        this.subscriptions = new ConcurrentHashMap<>();
        addListener(new Listener() {
            @Override
            public void stopping(State from) {
                stopRequested.complete(null);
            }
        }, MoreExecutors.directExecutor());
    }

    @Override
    public RelayUri getRelayUri() {
        return this.relayUri;
    }

    @Override
    public Flux<Response> subscribe(ReqRequest req, SubscribeOptions options) {
        checkRunning();

        SubscriptionId subscriptionId = SubscriptionId.of(req.getId());

        return Flux.defer(() -> {
            SubscriptionContext ctx = new SubscriptionContext(req, options);
            return router.listen(subscriptionId, ctx)
                    .doOnSubscribe(s -> openSubscription(subscriptionId, ctx))
                    .doOnCancel(() -> endSubscription(subscriptionId, ctx));
        });
    }

    @Override
    public Flux<Event> subscribeToEvents(ReqRequest req, SubscribeOptions options) {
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

    @Override
    public Flux<Response> attachTo(SubscriptionId id) {
        checkRunning();

        return router.listen(id);
    }

    @Override
    public Flux<Response> attach() {
        checkRunning();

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
            return awaitSent(sent);
        });
    }

    @Override
    public Mono<OkResponse> send(Event event) {
        Request request = Request.newBuilder()
                .setEvent(EventRequest.newBuilder()
                        .setEvent(event)
                        .build())
                .build();
        return sendAndAwaitOk(event, request)
                .flatMap(ok -> !ok.getSuccess() && isAuthRequired(ok.getMessage())
                        ? authenticate().flatMap(accepted -> accepted ? sendAndAwaitOk(event, request) : Mono.just(ok))
                        : Mono.just(ok));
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

    private static boolean isAuthRequired(String reason) {
        return reason.startsWith("auth-required:");
    }

    private void onChallenge(String sessionId, String value) {
        Challenge challenge = new Challenge(sessionId, value);
        this.latestChallenge = challenge;
        challenges.emitNext(challenge, Sinks.EmitFailureHandler.busyLooping(Duration.ofSeconds(1)));
    }

    /**
     * Answers the challenge of the current connection, once per challenge. Waits for the challenge if the relay has
     * not sent one yet (NIP-42: relays may send it at any time, e.g. right after the refusal), until it arrives, the
     * connection is lost, the client stops or {@code authChallengeTimeout} has passed.
     *
     * @return whether the relay accepted the authentication
     */
    private Mono<Boolean> authenticate() {
        WebSocketSession current = this.session;
        if (authenticator == null || current == null || !current.isOpen()) {
            return Mono.just(false);
        }
        String sessionId = current.getId();
        // subscribed before reading the latest challenge or the state of the connection: a change in between is seen
        Mono<Challenge> arrived = Mono.firstWithValue(
                challenges.asFlux().filter(it -> it.sessionId().equals(sessionId)).next(),
                Mono.fromSupplier(() -> this.latestChallenge).filter(it -> it.sessionId().equals(sessionId)));
        Mono<Challenge> lost = Flux.merge(
                        closedSessionIds.asFlux().filter(sessionId::equals),
                        Mono.just(sessionId).filter(it -> !current.isOpen()))
                .next()
                .then(Mono.empty());
        Mono<Challenge> stopped = stopping.asMono().then(Mono.error(this::stoppedException));
        return Mono.firstWithSignal(arrived.timeout(authChallengeTimeout, Mono.empty()), lost, stopped)
                // not on the thread reading from the connection
                .publishOn(deliveryScheduler)
                .flatMap(it -> answerLatestChallenge())
                .defaultIfEmpty(false);
    }

    /**
     * Answers the latest challenge of the current connection, once per challenge.
     *
     * @return whether the relay accepted the authentication
     */
    private Mono<Boolean> answerLatestChallenge() {
        // read before the challenge: an authentication of a newer challenge installed meanwhile is never replaced
        Authentication existing = authentication.get();
        Challenge challenge = this.latestChallenge;
        WebSocketSession current = this.session;
        if (authenticator == null || challenge == null || current == null
            || !challenge.sessionId().equals(current.getId())) {
            return Mono.just(false);
        }
        // by value: relays send the same challenge again, e.g. with every refusal
        if (existing != null && existing.challenge().equals(challenge)) {
            return existing.accepted();
        }
        Mono<Event> signed = Mono.defer(() -> authenticator.authenticate(challenge.value(), relayUri));
        // the stop error is delivered like other results: not on the thread stopping the client
        Mono<Event> stopped = stopping.asMono().publishOn(deliveryScheduler).then(Mono.error(this::stoppedException));
        Mono<Boolean> accepted = Mono.firstWithSignal(signed, stopped)
                // only on the connection of the challenge
                .flatMap(event -> sendAndAwaitOk(event, authRequest(event), challenge.sessionId()))
                .map(OkResponse::getSuccess)
                .defaultIfEmpty(false)
                .onErrorResume(e -> !(e instanceof ClientStoppedException), e -> {
                    log.warn("Error while authenticating to relay {}: {}", relayUri.getUri(), e.getMessage());
                    return Mono.just(false);
                })
                .cache();
        Authentication created = new Authentication(challenge, accepted);
        return authentication.compareAndSet(existing, created) ? accepted : answerLatestChallenge();
    }

    @Override
    public Mono<OkResponse> auth(Event event) {
        return Mono.defer(() -> {
            // an AUTH answers the challenge of its connection: it is never sent on another one (if that connection is
            // lost already, it fails right away)
            WebSocketSession current = this.session;
            return sendAndAwaitOk(event, authRequest(event), current != null ? current.getId() : null);
        });
    }

    private static Request authRequest(Event event) {
        return Request.newBuilder()
                .setAuth(AuthRequest.newBuilder()
                        .setEvent(event)
                        .build())
                .build();
    }

    @Override
    public Mono<CountResult> count(CountRequest request) {
        checkRunning();

        return countOnce(request).onErrorResume(e -> e instanceof SubscriptionClosedException closed
                                                      && isAuthRequired(closed.getReason())
                ? authenticate().flatMap(accepted -> accepted ? countOnce(request) : Mono.error(e))
                : Mono.error(e));
    }

    private Mono<CountResult> countOnce(CountRequest request) {
        SubscriptionId queryId = SubscriptionId.of(request.getId());
        Request countRequest = Request.newBuilder()
                .setCount(request)
                .build();

        return Mono.defer(() -> {
            Unanswered pending = new Unanswered(countRequest, null);
            unanswered.add(pending);
            Mono<Response> sendRequest = Mono.defer(() -> awaitSent(queue(countRequest, pending))).then(Mono.empty());

            // the consumer is registered before the request is sent, so that the count cannot be missed
            return router.listen(queryId, new CountOwner())
                    .mergeWith(sendRequest)
                    .<CountResult>handle((response, sink) -> {
                        switch (response.getKindCase()) {
                            case COUNT -> sink.next(response.getCount().getResult());
                            case CLOSED -> sink.error(SubscriptionClosedException.of(response.getClosed()));
                            default -> {
                            }
                        }
                    })
                    .next()
                    // the consumers are completed when the client stops
                    .switchIfEmpty(Mono.error(this::stoppedException))
                    .doFinally(signal -> answered(pending));
        });
    }

    @Override
    public boolean isConnected() {
        return this.session != null && this.session.isOpen();
    }

    private boolean isCurrentSession(String sessionId) {
        WebSocketSession current = this.session;
        return current != null && current.isOpen() && current.getId().equals(sessionId);
    }

    @Override
    public Mono<Boolean> reconnect(Duration delay) {
        if (state() != State.RUNNING) {
            return Mono.just(false);
        }


        Mono<Boolean> attempt = Mono.fromCallable(() -> {
            State serviceState = this.state();
            if (serviceState != State.RUNNING) {
                log.warn("Not reconnecting as service is in state {}", serviceState);
                return false;
            }

            WebSocketSession previous = this.session;
            closeSession();
            // no OK can arrive for an AUTH of the closed connection, even if the new one cannot be opened
            if (previous != null) {
                failUnansweredAuth(previous.getId());
            }
            if (!openSession() || state() != State.RUNNING) {
                // stopping may have been forced meanwhile: then its teardown missed this connection
                closeSession();
                return false;
            }
            try {
                resubscribe();
                establishSession();
                resendUnanswered();
                sendHeldRequests();
            } catch (RuntimeException e) {
                // the attempt failed: its connection must not stay open
                closeSession();
                throw e;
            }

            return true;

        }).delaySubscription(delay, Schedulers.fromExecutor(connectionExecutor));

        // a pending attempt is dropped when the client stops
        return Mono.firstWithSignal(attempt, stopping.asMono().then(Mono.just(false)))
                .publishOn(deliveryScheduler);
    }

    @Override
    public void giveUp(Throwable cause) {
        log.error("Giving up on relay {}: {}", this.relayUri.getUri(), cause.getMessage());
        this.giveUpCause = cause;
        stopAsync();
    }

    @Override
    protected Scheduler scheduler() {
        return this.heartbeatScheduler;
    }

    @Override
    protected void runOneIteration() {
        if (heartbeatTimeout != null) {
            // also if the ping cannot be sent, e.g. as a write is blocked: then no answer arrives either
            long pingNanos = System.nanoTime();
            WebSocketSession pinged = this.session;
            Mono.delay(heartbeatTimeout, Schedulers.boundedElastic())
                    .subscribe(it -> closeIfSilentSince(pinged, pingNanos));
        }
        // on the connection thread: a blocked write must not block stopping, which waits for this method
        if (pingQueued.compareAndSet(false, true)) {
            try {
                connectionExecutor.execute(() -> {
                    pingQueued.set(false);
                    sendPing();
                });
            } catch (RejectedExecutionException e) {
                pingQueued.set(false);
            }
        }
    }

    private void closeIfSilentSince(WebSocketSession pinged, long pingNanos) {
        if (pinged == null || pinged != this.session || !pinged.isOpen() || lastReceivedNanos - pingNanos >= 0) {
            return;
        }
        log.warn("No message from relay {} within {} after ping: closing the connection", relayUri.getUri(),
                heartbeatTimeout);
        try {
            pinged.close(CloseStatus.SESSION_NOT_RELIABLE);
        } catch (IOException e) {
            log.warn("Error while closing the connection to relay {}: {}", relayUri.getUri(), e.getMessage());
        }
    }

    private void sendPing() {
        WebSocketSession current = this.session;
        if (current != null && current.isOpen()) {
            log.trace("Sending ping to {}", current.getRemoteAddress());
            try {
                current.sendMessage(new PingMessage());
            } catch (IOException e) {
                log.warn("Error while sending ping message: {}", e.getMessage());
            }
        }
    }

    @Override
    protected void startUp() throws ExecutionException, InterruptedException, TimeoutException {
        Backoff backoff = new Backoff(connectRetryDelay, connectRetryMaxDelay);
        for (int attempt = 1; ; attempt++) {
            try {
                if (openSession()) {
                    establishSession();
                }
                // else the service stops right after starting
                return;
            } catch (ExecutionException | TimeoutException | RuntimeException e) {
                closeSession();
                if (attempt >= connectAttempts) {
                    throw e;
                }
                log.warn("Error while connecting to relay {} (attempt {} of {}): {}", relayUri.getUri(), attempt,
                        connectAttempts, e.getMessage());
                if (!awaitUnlessStopped(backoff.nextDelay())) {
                    // the service stops right after starting
                    return;
                }
            }
        }
    }

    /**
     * @return whether {@code delay} has passed, {@code false} if the service is stopped meanwhile
     */
    private boolean awaitUnlessStopped(Duration delay) throws InterruptedException {
        try {
            stopRequested.get(delay.toNanos(), TimeUnit.NANOSECONDS);
            return false;
        } catch (TimeoutException e) {
            return true;
        } catch (ExecutionException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    protected void shutDown() {
        stopping.tryEmitEmpty();
        long deadline = System.nanoTime() + shutdownTimeout.toNanos();

        // on the connection thread, after a reconnect in progress: no connection is left open
        try {
            connectionExecutor.submit(() -> {
                log.info("Closing {} subscriptions on relay {}", this.subscriptions.size(), this.relayUri.getUri());
                closeSubscriptions();
                closeSession();
                failHeldRequests(stoppedException());
            }).get(remaining(deadline).toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Interrupted while closing the connection to relay {}", this.relayUri.getUri());
        } catch (ExecutionException | TimeoutException e) {
            log.warn("Error while closing the connection to relay {}: {}", this.relayUri.getUri(), e.getMessage());
        }

        router.completeAll();

        boolean success = MoreExecutors.shutdownAndAwaitTermination(this.connectionExecutor, remaining(deadline));
        if (!success) {
            log.warn("Could not cleanly shutdown connection executor");
        }
        // the teardown did not run if the connection thread was blocked, e.g. by a write
        failHeldRequests(stoppedException());
        stopped.tryEmitEmpty();
        if (this.session != null && this.session.isOpen()) {
            // not waited for: closing might block as well (e.g. Tomcat waits for the blocked write up to 20 seconds)
            Thread.ofVirtual().name("nostr-close-" + serviceId).start(this::closeSession);
        }
    }

    private static Duration remaining(long deadline) {
        return Duration.ofNanos(Math.max(0, deadline - System.nanoTime()));
    }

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

    /**
     * Escapes line breaks (no forged log lines) and limits the length of text that might come from the relay.
     */
    @VisibleForTesting
    static String loggable(String text) {
        if (text == null) {
            return "";
        }
        String escaped = text.replace("\r", "\\r").replace("\n", "\\n");
        return escaped.length() <= maxLoggedLength ? escaped : escaped.substring(0, maxLoggedLength) + "...";
    }

    private void checkRunning() {
        State state = state();
        checkState(state == State.RUNNING, "Client is not running (%s)", state);
    }

    private void checkOpenSession() {
        checkState(this.session != null && this.session.isOpen(), "Session must be open");
    }

    private Mono<OkResponse> sendAndAwaitOk(Event event, Request request) {
        return sendAndAwaitOk(event, request, null);
    }

    /**
     * @param sessionId the only connection the request may be sent on, null for any
     */
    private Mono<OkResponse> sendAndAwaitOk(Event event, Request request, String sessionId) {
        return Mono.defer(() -> {
            Unanswered pending = new Unanswered(request, sessionId);
            unanswered.add(pending);
            // the consumer is registered before the request is sent, so that the OK cannot be missed
            return router.listenForOk(event.getId())
                    .mergeWith(Mono.defer(() -> awaitSent(queue(request, pending))).then(Mono.empty()))
                    .next()
                    // the consumer is completed when the client stops
                    .switchIfEmpty(Mono.error(this::stoppedException))
                    .doFinally(signal -> answered(pending));
        });
    }

    // the consumer is gone (answered, failed or cancelled): a request held meanwhile is dropped
    private void answered(Unanswered pending) {
        pending.abandoned = true;
        unanswered.remove(pending);
        synchronized (heldRequests) {
            heldRequests.remove(pending);
        }
    }

    private Mono<Void> awaitSent(CompletableFuture<Void> sent) {
        // requests dropped by a forced stop are never sent
        return Mono.firstWithSignal(Mono.fromFuture(sent, true),
                        stopped.asMono().then(Mono.error(this::stoppedException)))
                .publishOn(deliveryScheduler);
    }


    private CompletableFuture<Void> queue(Request request) {
        return queue(request, null);
    }

    private CompletableFuture<Void> queue(Request request, Unanswered unanswered) {
        CompletableFuture<Void> sent = new CompletableFuture<>();
        queue(() -> sendOrHold(request, sent, unanswered)).exceptionally(e -> {
            sent.completeExceptionally(unwrap(e));
            return null;
        });
        return sent;
    }

    private CompletableFuture<Void> queue(Runnable task) {
        // a client that has never been started is never shut down: its thread must not be started
        State state = state();
        if (state == State.NEW || state == State.STARTING) {
            return CompletableFuture.failedFuture(new IllegalStateException("Client is not running (%s)".formatted(state)));
        }
        if (state != State.RUNNING && state != State.STOPPING) {
            return CompletableFuture.failedFuture(stoppedException());
        }
        try {
            return CompletableFuture.runAsync(task, connectionExecutor);
        } catch (RejectedExecutionException e) {
            return CompletableFuture.failedFuture(stoppedException());
        }
    }

    /**
     * Sends the request, or holds it while the connection is lost (connection thread only).
     */
    private void sendOrHold(Request request, CompletableFuture<Void> sent, Unanswered unanswered) {
        if (unanswered != null && unanswered.sessionId != null && !isCurrentSession(unanswered.sessionId)) {
            sent.completeExceptionally(new ConnectionLostException(
                    "Connection lost before the AUTH was sent: its challenge belongs to the lost connection"));
            return;
        }
        if (!isConnected()) {
            if (request.hasClose()) {
                // the subscription is not reopened after the reconnect: nothing to close
                sent.complete(null);
            } else if (unanswered != null && unanswered.abandoned) {
                // its consumer is gone already
                sent.cancel(false);
            } else if (!hold(new HeldRequest(request, sent, unanswered))) {
                sent.completeExceptionally(stoppedException());
            }
            return;
        }
        try {
            String sessionId = this.session.getId();
            send(request);
            if (unanswered != null) {
                unanswered.written = true;
                if (request.hasAuth() && !isCurrentSession(sessionId)) {
                    // e.g. closed without the close callback having run yet
                    failUnansweredAuth(sessionId);
                }
            }
            sent.complete(null);
        } catch (RuntimeException e) {
            sent.completeExceptionally(e);
        }
    }

    /**
     * @return {@code false} if the client is not running: then nothing is held anymore, see {@link #shutDown()}
     */
    private boolean hold(HeldRequest request) {
        synchronized (heldRequests) {
            if (state() != State.RUNNING) {
                return false;
            }
            if (request.unanswered() != null && request.unanswered().abandoned) {
                // its consumer is gone meanwhile (answered() sets the flag before removing it under this lock)
                request.sent().cancel(false);
                return true;
            }
            heldRequests.put(request.unanswered() != null ? request.unanswered() : request.sent(), request);
            return true;
        }
    }

    // after the reconnect, in the order they have been issued (connection thread only)
    private void sendHeldRequests() {
        List<HeldRequest> held;
        synchronized (heldRequests) {
            held = List.copyOf(heldRequests.values());
            heldRequests.clear();
        }
        // requests whose consumer is gone (e.g. timed out) while the connection was lost are dropped
        held.stream()
                .filter(it -> it.unanswered() == null || !it.unanswered().abandoned)
                .forEach(it -> sendOrHold(it.request(), it.sent(), it.unanswered()));
    }

    // after the reconnect, before the held requests (connection thread only)
    private void resendUnanswered() {
        String current = this.session.getId();
        failUnansweredAuth(it -> !current.equals(it.sessionId) && (it.sessionId != null || it.written));
        for (Unanswered it : unanswered) {
            if (it.written && !it.request.hasAuth()) {
                send(it.request);
            }
        }
    }

    // an AUTH answers the challenge of its connection: it fails when that connection is lost, even if its write is
    // still blocked (like in go-nostr), and is never sent on another one
    private void failUnansweredAuth(String sessionId) {
        failUnansweredAuth(it -> sessionId.equals(it.sessionId) || (it.sessionId == null && it.written));
    }

    private void failUnansweredAuth(Predicate<Unanswered> lost) {
        for (Unanswered it : unanswered) {
            if (it.request.hasAuth() && lost.test(it) && unanswered.remove(it)) {
                router.errorOk(it.request.getAuth().getEvent().getId(), new ConnectionLostException(
                        "Connection lost before the relay answered the AUTH: authenticate again on the new connection"));
            }
        }
    }

    private void failHeldRequests(Throwable cause) {
        List<HeldRequest> held;
        synchronized (heldRequests) {
            held = List.copyOf(heldRequests.values());
            heldRequests.clear();
        }
        held.forEach(it -> it.sent().completeExceptionally(cause));
    }

    private void onResponse(Response response) {
        Optional<SubscriptionId> subscriptionId = MoreResponses.subscriptionId(response);
        if (response.hasClosed() && subscriptionId.filter(id -> resubscribeAfterAuthentication(id, response)).isPresent()) {
            return;
        }
        // removed before routing: a consumer cancelling on CLOSED must not send a CLOSE
        SubscriptionContext closed = response.hasClosed() ? subscriptionId.map(this::onClosedByRelay).orElse(null) : null;
        // looked up before routing: a consumer might replace the subscription meanwhile
        SubscriptionContext ended = response.hasEose() ? subscriptionId.map(subscriptions::get).orElse(null) : null;

        router.route(response);

        subscriptionId.ifPresent(id -> {
            switch (response.getKindCase()) {
                case CLOSED -> router.completeExceptOtherOwners(id, closed);
                case EOSE -> {
                    if (ended != null && ended.options.isCloseOnEndOfStream()) {
                        endSubscription(id, ended);
                    }
                }

                default -> {
                }
            }
        });
    }

    /**
     * Keeps a subscription the relay closed with {@code auth-required:} open while authenticating, once per connection:
     * then its REQ is sent once more, or the CLOSED is passed on.
     *
     * @return whether the CLOSED is held back
     */
    private boolean resubscribeAfterAuthentication(SubscriptionId id, Response closedResponse) {
        if (authenticator == null || !isAuthRequired(closedResponse.getClosed().getMessage())) {
            return false;
        }
        SubscriptionContext ctx;
        synchronized (subscriptionLock) {
            ctx = subscriptions.get(id);
            // the CLOSED of a replacing subscription may be meant for the replaced one
            if (ctx == null || ctx.replacing || ctx.authenticating) {
                return false;
            }
            ctx.authenticating = true;
        }
        // consumers of all responses and counts with the same id see the CLOSED now (it may refuse a count: counts
        // authenticate themselves), the subscription only if authenticating fails
        router.routeToAll(closedResponse);
        router.routeTo(id, owner -> owner instanceof CountOwner, closedResponse);
        WebSocketSession refusing = this.session;
        authenticate().subscribe(accepted -> {
            if (refusing == null || refusing != this.session || !refusing.isOpen()) {
                // the connection has been lost meanwhile: the REQ is sent again on the new one
                return;
            }
            if (accepted) {
                queue(() -> {
                    if (subscriptions.get(id) == ctx && refusing == this.session && isConnected()) {
                        send(reqRequest(ctx));
                    }
                }).exceptionally(e -> {
                    if (subscriptions.remove(id, ctx)) {
                        router.errorExceptOtherOwners(id, ctx, unwrap(e));
                    }
                    return null;
                });
            } else {
                passOnHeldBackClosed(id, ctx, closedResponse);
            }
        }, e -> log.debug("Not resubscribing {} after authenticating: {}", id.getId(), e.getMessage()));
        return true;
    }

    // passes on the CLOSED held back while authenticating to the subscription it belongs to, if still open: consumers
    // attached to the id follow a replacing subscription (consumers of all responses have seen the CLOSED already)
    private void passOnHeldBackClosed(SubscriptionId id, SubscriptionContext ctx, Response closedResponse) {
        synchronized (subscriptionLock) {
            if (!subscriptions.remove(id, ctx)) {
                return;
            }
        }
        router.routeExceptOtherOwners(id, ctx, closedResponse);
        router.completeExceptOtherOwners(id, ctx);
    }

    /**
     * Removes the subscription closed by the relay. If it replaced another one, the CLOSED may be meant for the
     * replaced one: a CLOSE (sent after the new REQ) makes sure the relay does not keep it open.
     */
    private SubscriptionContext onClosedByRelay(SubscriptionId id) {
        synchronized (subscriptionLock) {
            SubscriptionContext closed = subscriptions.remove(id);
            if (closed != null && closed.replacing) {
                queueClose(id);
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

    /**
     * Registers the subscription and queues its REQ. A subscription with the same id is replaced (NIP-01).
     */
    private void openSubscription(SubscriptionId id, SubscriptionContext ctx) {
        SubscriptionContext replaced;
        synchronized (subscriptionLock) {
            replaced = subscriptions.put(id, ctx);
            ctx.replacing = replaced != null;
            queue(() -> {
                ctx.requested = true;
                // else the resubscribe after the reconnect sends it
                if (isConnected()) {
                    send(reqRequest(ctx));
                }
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
     * Completes the consumers of the subscription and queues its CLOSE. Does nothing if it has already ended or has
     * been replaced.
     */
    private void endSubscription(SubscriptionId id, SubscriptionContext ctx) {
        synchronized (subscriptionLock) {
            if (!subscriptions.remove(id, ctx)) {
                return;
            }
            queueClose(id);
        }
        router.completeExceptOtherOwners(id, ctx);
    }

    private void queueClose(SubscriptionId id) {
        queue(closeRequest(id)).exceptionally(e -> {
            log.warn("Error while closing subscription {}: {}", id.getId(), unwrap(e).getMessage());
            return null;
        });
    }

    private ClientStoppedException stoppedException() {
        Throwable cause = this.giveUpCause;
        if (cause != null) {
            return new ClientStoppedException("Client gave up on relay %s".formatted(relayUri.getUri()), cause);
        }
        // e.g. starting failed
        return state() == State.FAILED
                ? new ClientStoppedException("Client failed", failureCause())
                : new ClientStoppedException("Client has been stopped", null);
    }

    private static Throwable unwrap(Throwable e) {
        return e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
    }

    /**
     * Marks the session as fully set up: losing it from now on is a lost connection.
     *
     * @throws IllegalStateException if the session has been closed in the meantime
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
        closedSessionIds.emitNext(closedSession.getId(), Sinks.EmitFailureHandler.busyLooping(Duration.ofSeconds(1)));
        failUnansweredAuth(closedSession.getId());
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

    private static Request reqRequest(SubscriptionContext ctx) {
        return Request.newBuilder()
                .setReq(ctx.reqRequest)
                .build();
    }

    private static Request closeRequest(SubscriptionId id) {
        return Request.newBuilder()
                .setClose(CloseRequest.newBuilder()
                        .setId(id.getId())
                        .build())
                .build();
    }

    // subscriptions whose REQ is still queued send it themselves
    private void resubscribe() {
        for (SubscriptionContext ctx : this.subscriptions.values()) {
            synchronized (subscriptionLock) {
                // a new connection: the relay may require to authenticate again, and no response can belong to a
                // replaced subscription anymore
                ctx.authenticating = false;
                ctx.replacing = false;
            }
            if (ctx.requested) {
                this.send(reqRequest(ctx));
            }
        }
    }

    /**
     * @return whether connected, {@code false} if stopping has been requested meanwhile
     */
    private boolean openSession() throws InterruptedException, ExecutionException, TimeoutException {
        log.info("Trying to connect to relay {}", relayUri.getUri());

        if (this.session != null && this.session.isOpen()) {
            throw new IllegalStateException("Session is already present");
        }

        WebSocketHttpHeaders headers = new WebSocketHttpHeaders(HttpHeaders.copyOf(handshakeHeaders));
        CompletableFuture<WebSocketSession> connecting = client.execute(textWebSocketHandler, headers, relayUri.getUri());
        try {
            // a stop ends the wait: stopping must not wait for the connect timeout
            CompletableFuture.anyOf(connecting, stopRequested).get(connectTimeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (TimeoutException | InterruptedException e) {
            // the attempt goes on: a connection opened later must not stay open
            connecting.thenAccept(SimpleNostrClientService::closeAbandonedSession);
            throw e;
        }
        if (!connecting.isDone()) {
            log.info("Not waiting for the connection to relay {} anymore: stopping", relayUri.getUri());
            connecting.thenAccept(SimpleNostrClientService::closeAbandonedSession);
            return false;
        }
        this.session = new ConcurrentWebSocketSessionDecorator(connecting.get(), (int) Duration.ofSeconds(60).toMillis(), 512 * 1024);
        this.lastReceivedNanos = System.nanoTime();

        log.info("Successfully connected to relay {}", relayUri.getUri());
        return true;
    }

    private static void closeAbandonedSession(WebSocketSession abandoned) {
        log.debug("Closing connection opened after its attempt has been abandoned: {}", abandoned.getId());
        try {
            abandoned.close();
        } catch (IOException e) {
            log.debug("Error while closing abandoned connection {}: {}", abandoned.getId(), e.getMessage());
        }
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
                        this.send(closeRequest(id));
                        subscriptions.remove(id);
                    } catch (Exception e) {
                        log.warn("Error while closing subscription {}: {}", id.getId(), e.getMessage());
                    }
                }
            }
        }
    }

    /**
     * Waits till the messages issued so far have been sent.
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
    int heldRequestCount() {
        synchronized (heldRequests) {
            return heldRequests.size();
        }
    }

    @VisibleForTesting
    Duration getShutdownTimeout() {
        return this.shutdownTimeout;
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

        // null if disabled
        private Duration heartbeatTimeout = defaultHeartbeatTimeout;

        // a safety net against relays never sending a challenge: callers usually time out earlier
        private Duration authChallengeTimeout = Duration.ofSeconds(5);

        // null if none
        private Authenticator authenticator;

        private OnCloseHandler onCloseHandler;


        private int bufferSize = defaultBufferSize;

        private reactor.core.scheduler.Scheduler deliveryScheduler = Schedulers.boundedElastic();

        private Duration shutdownTimeout = defaultShutdownTimeout;

        private HttpHeaders handshakeHeaders = new HttpHeaders();

        private Duration connectTimeout = defaultConnectTimeout;

        private int connectAttempts = 1;

        private Duration connectRetryDelay = Duration.ofSeconds(1);

        private Duration connectRetryMaxDelay = Duration.ofSeconds(1);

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
            this.heartbeatInterval = Durations.checkPositive(heartbeatInterval, "heartbeatInterval");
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
         * falls further behind is terminated with a {@link SlowConsumerException} and its subscription is closed.
         */
        public Builder bufferSize(int bufferSize) {
            checkArgument(bufferSize > 0, "bufferSize must be positive");
            this.bufferSize = bufferSize;
            return this;
        }

        /**
         * The scheduler responses and results are emitted on (defaults to {@link Schedulers#boundedElastic()}); it
         * must not run tasks on the calling thread (like {@link Schedulers#immediate()}).
         *
         * <p>Consumers should not block: they share its threads, so a blocking consumer stalls others, which may then
         * fail with a {@link SlowConsumerException}. For blocking consumers use e.g.
         * {@code Schedulers.fromExecutorService(Executors.newVirtualThreadPerTaskExecutor())}.
         */
        public Builder deliveryScheduler(reactor.core.scheduler.Scheduler deliveryScheduler) {
            this.deliveryScheduler = requireNonNull(deliveryScheduler);
            return this;
        }

        /**
         * How long stopping may take (defaults to {@link #defaultShutdownTimeout}): then requests not sent fail and the
         * connection is closed in the background, e.g. if a write is blocked.
         */
        public Builder shutdownTimeout(Duration shutdownTimeout) {
            this.shutdownTimeout = Durations.checkPositive(shutdownTimeout, "shutdownTimeout");
            return this;
        }

        /**
         * Headers sent with every handshake, e.g. {@code User-Agent} (defaults to none).
         */
        public Builder handshakeHeaders(WebSocketHttpHeaders handshakeHeaders) {
            this.handshakeHeaders = HttpHeaders.copyOf(requireNonNull(handshakeHeaders));
            return this;
        }

        /**
         * How long opening a connection may take (defaults to {@link #defaultConnectTimeout}). Resolving the host name
         * of the relay is not included: it is bounded by the system resolver.
         */
        public Builder connectTimeout(Duration connectTimeout) {
            this.connectTimeout = Durations.checkPositive(connectTimeout, "connectTimeout");
            return this;
        }

        /**
         * How often starting tries to connect (defaults to once: fail fast), backing off exponentially from
         * {@code delay} up to {@code maxDelay}, with jitter; then the service fails with the last error.
         */
        public Builder connectAttempts(int maxAttempts, Duration delay, Duration maxDelay) {
            checkArgument(maxAttempts > 0, "maxAttempts must be positive");
            Durations.checkPositive(delay, "delay");
            Durations.checkPositive(maxDelay, "maxDelay");
            checkArgument(delay.compareTo(maxDelay) <= 0, "delay must not be greater than maxDelay");
            this.connectAttempts = maxAttempts;
            this.connectRetryDelay = delay;
            this.connectRetryMaxDelay = maxDelay;
            return this;
        }

        /**
         * How long to wait for the challenge of a relay that refused a request with {@code auth-required:} before
         * passing the refusal on (NIP-42: relays may send it at any time).
         */
        @VisibleForTesting
        Builder authChallengeTimeout(Duration authChallengeTimeout) {
            this.authChallengeTimeout = Durations.checkPositive(authChallengeTimeout, "authChallengeTimeout");
            return this;
        }

        /**
         * How long to wait for any message of the relay after a ping (defaults to {@link #defaultHeartbeatTimeout});
         * then the connection is closed as lost, and the {@link OnCloseHandler} is invoked.
         */
        public Builder heartbeatTimeout(Duration heartbeatTimeout) {
            this.heartbeatTimeout = Durations.checkPositive(heartbeatTimeout, "heartbeatTimeout");
            return this;
        }

        /**
         * Keeps connections the relay does not answer pings on: only failing writes are detected as lost.
         */
        public Builder disableHeartbeatTimeout() {
            this.heartbeatTimeout = null;
            return this;
        }

        /**
         * Authenticates (NIP-42) when the relay refuses a request with {@code auth-required:} (an event, count or
         * subscription), answering its latest challenge, then sends the request once more; a subscription once per
         * connection. Without a challenge yet, it waits up to 5 seconds for one (defaults to none: the refusal is
         * passed on).
         */
        public Builder authenticator(Authenticator authenticator) {
            this.authenticator = requireNonNull(authenticator);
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
    private static final class ResponseWebSocketHandler extends TextWebSocketHandler {
        @NonNull
        private final Consumer<Response> onResponse;

        @NonNull
        private final BiConsumer<WebSocketSession, CloseStatus> onConnectionClosed;

        // any message, also a pong, shows that the connection is alive
        @NonNull
        private final Runnable onAnyMessage;

        // session id and challenge of an AUTH message (NIP-42)
        @NonNull
        private final BiConsumer<String, String> onChallenge;

        @Override
        public void handleMessage(WebSocketSession session, WebSocketMessage<?> message) throws Exception {
            onAnyMessage.run();
            super.handleMessage(session, message);
        }

        // unreadable messages are logged at WARN once per session: a relay must not flood the log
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

            if (response.hasAuth()) {
                onChallenge.accept(session.getId(), response.getAuth().getChallenge());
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
