package org.tbk.nostr.example.embedded;

import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.proto.json.JsonReader;
import org.tbk.nostr.proto.json.JsonWriter;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * A client of the relay that knows nothing but websockets.
 */
final class TestClient implements AutoCloseable {
    private final BlockingQueue<String> messages = new LinkedBlockingQueue<>();
    private final WebSocket webSocket;
    private volatile String closed;

    /**
     * @param authorization the header of the handshake, or {@code null}
     */
    TestClient(String uri, String authorization) {
        WebSocket.Builder builder = HttpClient.newHttpClient().newWebSocketBuilder();
        if (authorization != null) {
            builder.header("Authorization", authorization);
        }
        this.webSocket = builder.buildAsync(URI.create(uri), new WebSocket.Listener() {
            private final StringBuilder buffer = new StringBuilder();

            @Override
            public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                buffer.append(data);
                if (last) {
                    messages.add(buffer.toString());
                    buffer.setLength(0);
                }
                webSocket.request(1);
                return null;
            }

            @Override
            public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                closed = statusCode + " " + reason;
                return null;
            }

            @Override
            public void onError(WebSocket webSocket, Throwable error) {
                closed = error.toString();
            }
        }).orTimeout(10, TimeUnit.SECONDS).join();
    }

    TestClient send(String message) {
        webSocket.sendText(message, true).orTimeout(10, TimeUnit.SECONDS).join();
        return this;
    }

    TestClient send(Event event) {
        return send("[\"EVENT\",%s]".formatted(JsonWriter.toJson(event)));
    }

    Response next() {
        return JsonReader.fromJson(nextMessage(), Response.newBuilder());
    }

    String nextMessage() {
        try {
            String message = messages.poll(10, TimeUnit.SECONDS);
            if (message == null) {
                throw new IllegalStateException("No message received, closed: " + closed);
            }
            return message;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /**
     * Subscribes, and skips the stored events.
     */
    TestClient subscribe() {
        send("[\"REQ\",\"all\",{}]");
        Response response = next();
        while (response.getKindCase() != Response.KindCase.EOSE) {
            response = next();
        }
        return this;
    }

    @Override
    public void close() {
        webSocket.abort();
    }
}
