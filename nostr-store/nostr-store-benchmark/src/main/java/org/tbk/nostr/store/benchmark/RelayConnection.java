package org.tbk.nostr.store.benchmark;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * A websocket connection to a relay: received messages are classified, timestamped on arrival and queued.
 */
final class RelayConnection implements AutoCloseable {

    enum Type {
        EVENT, EOSE, OK, CLOSED, NOTICE, OTHER, DISCONNECTED
    }

    /**
     * A message of a relay.
     *
     * @param nanos {@link System#nanoTime()} when the message was complete
     */
    record Message(Type type, String text, long nanos) {

        /**
         * Tells whether the second element of the message is the given string (a subscription or event id).
         */
        boolean isFor(String id) {
            int start = text.indexOf(',') + 1;
            while (start < text.length() && text.charAt(start) == ' ') {
                start++;
            }
            int end = start + 1 + id.length();
            return start > 0 && end < text.length() && text.charAt(start) == '"' && text.charAt(end) == '"' && text.startsWith(id, start + 1);
        }
    }

    /**
     * Assembles partial messages and queues complete ones.
     */
    private static final class Listener implements WebSocket.Listener {

        private final BlockingQueue<Message> inbox;

        private final StringBuilder partial = new StringBuilder();

        private Listener(BlockingQueue<Message> inbox) {
            this.inbox = inbox;
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            if (!last) {
                partial.append(data);
            } else {
                String text;
                if (partial.isEmpty()) {
                    text = data.toString();
                } else {
                    text = partial.append(data).toString();
                    partial.setLength(0);
                }
                inbox.add(new Message(typeOf(text), text, System.nanoTime()));
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            inbox.add(new Message(Type.DISCONNECTED, "closed by relay: %d %s".formatted(statusCode, reason), System.nanoTime()));
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            inbox.add(new Message(Type.DISCONNECTED, "error: " + error, System.nanoTime()));
        }
    }

    private static final Duration CONNECT_TIMEOUT = Duration.ofSeconds(30);

    private final BlockingQueue<Message> inbox;

    private final WebSocket socket;

    private RelayConnection(WebSocket socket, BlockingQueue<Message> inbox) {
        this.socket = socket;
        this.inbox = inbox;
    }

    static RelayConnection open(HttpClient client, URI uri) throws IOException {
        BlockingQueue<Message> inbox = new LinkedBlockingQueue<>();
        try {
            WebSocket socket = client.newWebSocketBuilder().connectTimeout(CONNECT_TIMEOUT).buildAsync(uri, new Listener(inbox))
                    .get(CONNECT_TIMEOUT.toSeconds() + 5, TimeUnit.SECONDS);
            return new RelayConnection(socket, inbox);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while connecting to " + uri, e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IOException("Cannot connect to " + uri + ": " + e, e);
        }
    }

    /**
     * Sends a text message and waits until it is written.
     */
    void send(String text) throws IOException {
        try {
            socket.sendText(text, true).get(60, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted while sending", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IOException("Cannot send: " + e, e);
        }
    }

    /**
     * Returns the next message, or {@code null} if none arrives before {@code deadlineNanos}.
     */
    Message next(long deadlineNanos) throws InterruptedException {
        return inbox.poll(Math.max(0, deadlineNanos - System.nanoTime()), TimeUnit.NANOSECONDS);
    }

    @Override
    public void close() {
        socket.abort();
    }

    private static Type typeOf(String text) {
        if (text.startsWith("[\"EVENT\"")) {
            return Type.EVENT;
        } else if (text.startsWith("[\"EOSE\"")) {
            return Type.EOSE;
        } else if (text.startsWith("[\"OK\"")) {
            return Type.OK;
        } else if (text.startsWith("[\"CLOSED\"")) {
            return Type.CLOSED;
        } else if (text.startsWith("[\"NOTICE\"")) {
            return Type.NOTICE;
        }
        return Type.OTHER;
    }
}
