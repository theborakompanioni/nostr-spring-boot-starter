package org.tbk.nostr.client;

import org.springframework.web.socket.*;
import org.springframework.web.socket.client.WebSocketClient;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.proto.json.JsonReader;
import org.tbk.nostr.proto.json.JsonWriter;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * A {@link WebSocketClient} that does not open a network connection: tests push relay responses into the
 * handler with {@link #receive(Response)} and inspect the requests sent by the client with {@link #sentRequests()}.
 */
class FakeWebSocketClient implements WebSocketClient {

    private final List<Request> sentRequests = new CopyOnWriteArrayList<>();

    private final AtomicInteger connectionCount = new AtomicInteger();

    private final AtomicInteger pingAttempts = new AtomicInteger();

    private volatile WebSocketHandler handler;

    private volatile WebSocketSession session;

    private volatile WebSocketHttpHeaders handshakeHeaders;

    private final AtomicBoolean failSends = new AtomicBoolean();

    private final AtomicBoolean ignorePings = new AtomicBoolean();

    private final AtomicBoolean dropConnectionsOnSend = new AtomicBoolean();

    private final AtomicBoolean dropConnectionsAfterSend = new AtomicBoolean();

    private final AtomicReference<CountDownLatch> stalledSends = new AtomicReference<>(new CountDownLatch(0));

    private final AtomicBoolean stallNextSend = new AtomicBoolean();

    private final AtomicBoolean stallClosesWhileSendsStall = new AtomicBoolean();

    private volatile CountDownLatch stalledNextSend = new CountDownLatch(0);

    // sends currently blocked by stallSends() or stallNextSend()
    private final AtomicInteger stalledSendCount = new AtomicInteger();

    @Override
    public CompletableFuture<WebSocketSession> execute(WebSocketHandler webSocketHandler, String uriTemplate, Object... uriVariables) {
        return execute(webSocketHandler, null, URI.create(uriTemplate));
    }

    private volatile CountDownLatch stalledConnect = new CountDownLatch(0);

    private volatile CountDownLatch connecting = new CountDownLatch(0);

    /**
     * Lets the next connection attempt block until {@link #resumeConnect()}, e.g. like a slow handshake.
     *
     * @return a latch released when the attempt has started
     */
    CountDownLatch stallNextConnect() {
        ignoreInterrupts = false;
        stalledConnect = new CountDownLatch(1);
        connecting = new CountDownLatch(1);
        return connecting;
    }

    private final AtomicBoolean neverConnect = new AtomicBoolean();

    private volatile CompletableFuture<WebSocketSession> pendingConnect;

    private final AtomicInteger failingConnects = new AtomicInteger();

    private final AtomicInteger connectAttempts = new AtomicInteger();

    private final List<Long> connectAttemptNanos = new CopyOnWriteArrayList<>();

    /**
     * Lets the next {@code count} connection attempts fail, e.g. like a relay refusing connections.
     */
    void failNextConnects(int count) {
        failingConnects.set(count);
    }

    /**
     * @return the number of connection attempts, including failed ones
     */
    int connectAttempts() {
        return connectAttempts.get();
    }

    /**
     * @return the time between consecutive connection attempts
     */
    List<java.time.Duration> connectAttemptGaps() {
        List<Long> nanos = List.copyOf(connectAttemptNanos);
        return java.util.stream.IntStream.range(1, nanos.size())
                .mapToObj(i -> java.time.Duration.ofNanos(nanos.get(i) - nanos.get(i - 1)))
                .toList();
    }

    /**
     * Lets connection attempts not complete until {@link #completePendingConnect()}, e.g. like an unresponsive relay.
     */
    void neverConnect() {
        neverConnect.set(true);
    }

    /**
     * Completes the latest connection attempt held back by {@link #neverConnect()}, e.g. like a relay responding late.
     */
    void completePendingConnect() {
        this.session = newSession(handler);
        this.connectionCount.incrementAndGet();
        pendingConnect.complete(session);
    }

    private volatile boolean ignoreInterrupts;

    /**
     * Like {@link #stallNextConnect()}, but the attempt ignores interrupts, e.g. like a connect just completing.
     */
    CountDownLatch stallNextConnectUninterruptibly() {
        CountDownLatch latch = stallNextConnect();
        ignoreInterrupts = true;
        return latch;
    }

    void resumeConnect() {
        stalledConnect.countDown();
    }

    /**
     * @return whether the latest connection is open
     */
    boolean isConnected() {
        WebSocketSession current = session;
        return current != null && current.isOpen();
    }

    @Override
    public CompletableFuture<WebSocketSession> execute(WebSocketHandler webSocketHandler, WebSocketHttpHeaders headers, URI uri) {
        connecting.countDown();
        try {
            if (ignoreInterrupts) {
                com.google.common.util.concurrent.Uninterruptibles.awaitUninterruptibly(stalledConnect);
            } else {
                stalledConnect.await();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return CompletableFuture.failedFuture(e);
        }
        this.handshakeHeaders = headers;
        this.handler = webSocketHandler;
        connectAttempts.incrementAndGet();
        connectAttemptNanos.add(System.nanoTime());
        if (failingConnects.getAndUpdate(it -> Math.max(0, it - 1)) > 0) {
            return CompletableFuture.failedFuture(new IOException("Connection refused"));
        }
        if (neverConnect.get()) {
            pendingConnect = new CompletableFuture<>();
            return pendingConnect;
        }
        this.session = newSession(webSocketHandler);
        this.connectionCount.incrementAndGet();
        return CompletableFuture.completedFuture(session);
    }

    /**
     * @return the handshake headers of the latest connection attempt
     */
    WebSocketHttpHeaders handshakeHeaders() {
        return handshakeHeaders;
    }

    void receive(Response response) {
        receive(JsonWriter.toJson(response));
    }

    void receive(String payload) {
        try {
            handler.handleMessage(session, new TextMessage(payload));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    /**
     * @return the number of ping messages sent, including failed attempts
     */
    int pingAttempts() {
        return pingAttempts.get();
    }

    /**
     * Closes the connection like the relay or the network would.
     */
    void disconnect(CloseStatus status) {
        try {
            session.close(status);
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }

    List<Request> sentRequests() {
        return List.copyOf(sentRequests);
    }

    /**
     * Lets the relay not answer pings with pongs (it answers them by default), e.g. like a dead connection.
     */
    void ignorePings() {
        ignorePings.set(true);
    }

    /**
     * Lets sending messages fail with an {@link IOException}, e.g. like a broken connection.
     */
    void failSends() {
        failSends.set(true);
    }

    /**
     * Lets the relay hang up when the client sends a text message (also on new connections): the send fails.
     */
    void dropConnectionsOnSend() {
        dropConnectionsOnSend.set(true);
    }

    /**
     * Lets the relay hang up right after it received a text message (also on new connections): the send succeeds.
     */
    void dropConnectionsAfterSend() {
        dropConnectionsAfterSend.set(true);
    }

    /**
     * Lets sending messages block until {@link #resumeSends()}, e.g. like a full TCP send buffer.
     */
    void stallSends() {
        stalledSends.set(new CountDownLatch(1));
    }

    /**
     * Lets the next send block until {@link #resumeSends()}: other sends (e.g. of other threads) are not blocked.
     */
    void stallNextSend() {
        stalledNextSend = new CountDownLatch(1);
        stallNextSend.set(true);
    }

    /**
     * Lets closing a connection block while sends are stalled, e.g. like Tomcat waiting for a blocked write before
     * sending the close frame.
     */
    void stallClosesWhileSendsStall() {
        stallClosesWhileSendsStall.set(true);
    }

    void resumeSends() {
        stalledSends.get().countDown();
        stalledNextSend.countDown();
    }

    /**
     * @return the number of sends currently blocked by {@link #stallSends()} or {@link #stallNextSend()}
     */
    int stalledSendCount() {
        return stalledSendCount.get();
    }

    int connectionCount() {
        return connectionCount.get();
    }

    /**
     * Like a real session, closing it (by the client or the relay) invokes {@link WebSocketHandler#afterConnectionClosed}.
     */
    private WebSocketSession newSession(WebSocketHandler sessionHandler) {
        WebSocketSession mock = mock(WebSocketSession.class);
        AtomicBoolean open = new AtomicBoolean(true);
        when(mock.getId()).thenReturn("fake-" + connectionCount.get());
        when(mock.isOpen()).thenAnswer(it -> open.get());
        try {
            doAnswer(it -> {
                WebSocketMessage<?> message = it.getArgument(0);
                if (message instanceof PingMessage) {
                    pingAttempts.incrementAndGet();
                }
                if (!open.get()) {
                    throw new IllegalStateException("The WebSocket session has been closed");
                }
                if (dropConnectionsOnSend.get() && message instanceof TextMessage) {
                    mock.close(CloseStatus.GOING_AWAY);
                    throw new IOException("Connection reset by peer");
                }
                if (failSends.get()) {
                    throw new IOException("Broken pipe");
                }
                CountDownLatch stall = message instanceof TextMessage && stallNextSend.compareAndSet(true, false)
                        ? stalledNextSend
                        : stalledSends.get();
                if (stall.getCount() > 0) {
                    stalledSendCount.incrementAndGet();
                    try {
                        stall.await();
                    } finally {
                        stalledSendCount.decrementAndGet();
                    }
                }
                if (message instanceof PingMessage && !ignorePings.get()) {
                    sessionHandler.handleMessage(mock, new PongMessage());
                }
                if (message instanceof TextMessage text) {
                    sentRequests.add(JsonReader.fromJson(text.getPayload(), Request.newBuilder()));
                    if (dropConnectionsAfterSend.get()) {
                        mock.close(CloseStatus.GOING_AWAY);
                    }
                }
                return null;
            }).when(mock).sendMessage(any());
            doAnswer(it -> {
                mock.close(CloseStatus.NORMAL);
                return null;
            }).when(mock).close();
            doAnswer(it -> {
                if (stallClosesWhileSendsStall.get()) {
                    stalledSends.get().await();
                }
                if (open.getAndSet(false)) {
                    sessionHandler.afterConnectionClosed(mock, it.getArgument(0));
                }
                return null;
            }).when(mock).close(any(CloseStatus.class));
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return mock;
    }
}
