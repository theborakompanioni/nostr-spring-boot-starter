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
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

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

    private final AtomicBoolean open = new AtomicBoolean();

    private final AtomicBoolean failSends = new AtomicBoolean();

    @Override
    public CompletableFuture<WebSocketSession> execute(WebSocketHandler webSocketHandler, String uriTemplate, Object... uriVariables) {
        return execute(webSocketHandler, null, URI.create(uriTemplate));
    }

    @Override
    public CompletableFuture<WebSocketSession> execute(WebSocketHandler webSocketHandler, WebSocketHttpHeaders headers, URI uri) {
        this.handler = webSocketHandler;
        this.session = newSession();
        this.open.set(true);
        this.connectionCount.incrementAndGet();
        return CompletableFuture.completedFuture(session);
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

    void disconnect(CloseStatus status) {
        open.set(false);
        try {
            handler.afterConnectionClosed(session, status);
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    List<Request> sentRequests() {
        return List.copyOf(sentRequests);
    }

    /**
     * Lets sending messages fail with an {@link IOException}, e.g. like a broken connection.
     */
    void failSends() {
        failSends.set(true);
    }

    int connectionCount() {
        return connectionCount.get();
    }

    private WebSocketSession newSession() {
        WebSocketSession mock = mock(WebSocketSession.class);
        when(mock.getId()).thenReturn("fake-" + connectionCount.get());
        when(mock.isOpen()).thenAnswer(it -> open.get());
        try {
            doAnswer(it -> {
                WebSocketMessage<?> message = it.getArgument(0);
                if (message instanceof PingMessage) {
                    pingAttempts.incrementAndGet();
                }
                if (failSends.get()) {
                    throw new IOException("Broken pipe");
                }
                if (message instanceof TextMessage text) {
                    sentRequests.add(JsonReader.fromJson(text.getPayload(), Request.newBuilder()));
                }
                return null;
            }).when(mock).sendMessage(any());
            doAnswer(it -> {
                open.set(false);
                return null;
            }).when(mock).close();
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
        return mock;
    }
}
