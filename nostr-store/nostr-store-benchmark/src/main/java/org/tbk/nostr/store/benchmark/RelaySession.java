package org.tbk.nostr.store.benchmark;

import tools.jackson.jr.ob.JSON;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Publishes events and runs requests on one connection, one at a time, and reconnects if the connection is lost.
 */
final class RelaySession implements AutoCloseable {

    /**
     * The outcome of a {@code REQ}.
     *
     * @param eoseNanos       time from sending {@code REQ} to {@code EOSE}, or -1 if there was none
     * @param firstEventNanos time from sending {@code REQ} to the first {@code EVENT}, or -1 if there was none
     * @param ids             the ids of the events in the order received, if they were asked for
     * @param closed          the message of a {@code CLOSED} answer, or {@code null}
     * @param notices         the messages of {@code NOTICE} answers
     * @param failure         why there was no answer at all (timeout, connection lost), or {@code null}
     */
    record QueryResult(long eoseNanos, long firstEventNanos, int events, List<String> ids, String closed, List<String> notices, String failure) {
    }

    private static final String ID_KEY = "\"id\":\"";

    private final HttpClient client;

    private final URI uri;

    private final long timeoutNanos;

    private RelayConnection connection;

    private int reconnects;

    RelaySession(HttpClient client, URI uri, long timeoutNanos) {
        this.client = client;
        this.uri = uri;
        this.timeoutNanos = timeoutNanos;
    }

    int reconnects() {
        return reconnects;
    }

    /**
     * Connects, if not connected.
     */
    void connect() throws IOException {
        if (connection == null) {
            connection = RelayConnection.open(client, uri);
        }
    }

    /**
     * Sends an event (a JSON object) and waits for its {@code OK}.
     */
    void publish(String eventJson, AckStats stats) throws IOException, InterruptedException {
        connect();
        int idStart = eventJson.indexOf(ID_KEY) + ID_KEY.length();
        String id = eventJson.substring(idStart, idStart + 64);
        long start = System.nanoTime();
        long deadline = start + timeoutNanos;
        try {
            connection.send("[\"EVENT\"," + eventJson + "]");
        } catch (IOException e) {
            stats.recordUnanswered();
            reconnect();
            return;
        }
        while (true) {
            RelayConnection.Message message = connection.next(deadline);
            if (message == null || message.type() == RelayConnection.Type.DISCONNECTED) {
                stats.recordUnanswered();
                reconnect();
                return;
            }
            if (message.type() == RelayConnection.Type.OK && message.isFor(id)) {
                stats.record(JSON.std.listFrom(message.text()), message.nanos() - start);
                return;
            }
            if (message.type() == RelayConnection.Type.NOTICE) {
                List<Object> notice = JSON.std.listFrom(message.text());
                stats.recordNotice(notice.size() > 1 ? String.valueOf(notice.get(1)) : "");
            }
        }
    }

    /**
     * Sends {@code ["REQ", <subscription id>, <filters>]}, waits for {@code EOSE} or {@code CLOSED} and closes the subscription.
     *
     * @param filters one or more filters as JSON, separated by commas
     */
    QueryResult query(String subscriptionId, String filters, boolean collectIds) throws IOException, InterruptedException {
        connect();
        List<String> ids = collectIds ? new ArrayList<>() : List.of();
        List<String> notices = new ArrayList<>(0);
        int events = 0;
        long firstEventNanos = -1;
        long start = System.nanoTime();
        long deadline = start + timeoutNanos;
        try {
            connection.send("[\"REQ\",\"" + subscriptionId + "\"," + filters + "]");
        } catch (IOException e) {
            reconnect();
            return new QueryResult(-1, -1, 0, ids, null, notices, "cannot send: " + e.getMessage());
        }
        while (true) {
            RelayConnection.Message message = connection.next(deadline);
            if (message == null || message.type() == RelayConnection.Type.DISCONNECTED) {
                reconnect();
                return new QueryResult(-1, firstEventNanos, events, ids, null, notices, message == null ? "timeout" : message.text());
            }
            switch (message.type()) {
                case EVENT -> {
                    if (message.isFor(subscriptionId)) {
                        if (events == 0) {
                            firstEventNanos = message.nanos() - start;
                        }
                        events++;
                        if (collectIds) {
                            ids.add(eventId(message.text()));
                        }
                    }
                }
                case EOSE -> {
                    if (message.isFor(subscriptionId)) {
                        connection.send("[\"CLOSE\",\"" + subscriptionId + "\"]");
                        return new QueryResult(message.nanos() - start, firstEventNanos, events, ids, null, notices, null);
                    }
                }
                case CLOSED -> {
                    if (message.isFor(subscriptionId)) {
                        List<Object> closed = JSON.std.listFrom(message.text());
                        return new QueryResult(-1, firstEventNanos, events, ids, closed.size() > 2 ? String.valueOf(closed.get(2)) : "", notices, null);
                    }
                }
                case NOTICE -> {
                    List<Object> notice = JSON.std.listFrom(message.text());
                    notices.add(notice.size() > 1 ? String.valueOf(notice.get(1)) : "");
                }
                default -> {
                    // answers to earlier requests
                }
            }
        }
    }

    private static String eventId(String eventMessage) throws IOException {
        List<Object> message = JSON.std.listFrom(eventMessage);
        if (message.size() > 2 && message.get(2) instanceof Map<?, ?> event) {
            return String.valueOf(event.get("id"));
        }
        throw new IOException("Unexpected EVENT message: " + eventMessage);
    }

    private void reconnect() throws IOException {
        close();
        reconnects++;
        connect();
    }

    @Override
    public void close() {
        if (connection != null) {
            connection.close();
            connection = null;
        }
    }
}
