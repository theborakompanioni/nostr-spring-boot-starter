package org.tbk.nostr.example.relay;

import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.proto.json.JsonReader;
import org.tbk.nostr.proto.json.JsonWriter;

import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

/**
 * A minimal websocket client sending raw text messages, e.g. messages that cannot be created with the protobuf model
 * (like filters with empty lists) or messages violating the protocol.
 */
final class RawNostrClient implements AutoCloseable {

    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(10);

    private final BlockingQueue<String> messages;

    private final WebSocket webSocket;

    private RawNostrClient(WebSocket webSocket, BlockingQueue<String> messages) {
        this.webSocket = webSocket;
        this.messages = messages;
    }

    static RawNostrClient connect(RelayUri relayUri) {
        return connect(relayUri, Map.of());
    }

    static RawNostrClient connect(RelayUri relayUri, Map<String, String> headers) {
        BlockingQueue<String> queue = new LinkedBlockingQueue<>();
        WebSocket.Builder builder = HttpClient.newHttpClient().newWebSocketBuilder();
        headers.forEach(builder::header);
        WebSocket webSocket = builder
                .buildAsync(relayUri.getUri(), new WebSocket.Listener() {
                    private final StringBuilder buffer = new StringBuilder();

                    @Override
                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        buffer.append(data);
                        if (last) {
                            queue.add(buffer.toString());
                            buffer.setLength(0);
                        }
                        webSocket.request(1);
                        return null;
                    }
                })
                .orTimeout(DEFAULT_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
                .join();
        return new RawNostrClient(webSocket, queue);
    }

    RawNostrClient send(String message) {
        webSocket.sendText(message, true).orTimeout(DEFAULT_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS).join();
        return this;
    }

    RawNostrClient send(Event event) {
        return send("[\"EVENT\",%s]".formatted(JsonWriter.toJson(event)));
    }

    /**
     * Returns the next message (raw).
     */
    String nextMessage() {
        try {
            String message = messages.poll(DEFAULT_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            if (message == null) {
                throw new IllegalStateException("No message received within %s".formatted(DEFAULT_TIMEOUT));
            }
            return message;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    Response next() {
        return JsonReader.fromJson(nextMessage(), Response.newBuilder());
    }

    /**
     * Returns the next response matching the given predicate, skipping all others (e.g. AUTH challenges or greetings).
     */
    Response next(Predicate<Response> predicate) {
        while (true) {
            Response response = next();
            if (predicate.test(response)) {
                return response;
            }
        }
    }

    /**
     * Collects all responses until (and including) the first response matching the given predicate.
     */
    List<Response> until(Predicate<Response> predicate) {
        List<Response> responses = new ArrayList<>();
        while (true) {
            Response response = next();
            responses.add(response);
            if (predicate.test(response)) {
                return responses;
            }
        }
    }

    /**
     * Returns the next message received within the given duration, if any.
     */
    Optional<String> poll(Duration timeout) {
        try {
            return Optional.ofNullable(messages.poll(timeout.toMillis(), TimeUnit.MILLISECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    @Override
    public void close() {
        webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "").orTimeout(DEFAULT_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS)
                .exceptionally(e -> null)
                .join();
    }
}
