package org.tbk.nostr.store.postgres;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/**
 * Tells the other processes which events have been stored, after their transactions committed.
 *
 * <p>Notifying inside the transactions would make their commits wait for each other. A single thread sends what
 * accumulated since its last notification, so the number of notifications does not grow with the load. Events
 * committed right before a crash may never be announced.
 */
final class PostgresNotifier implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(PostgresNotifier.class);

    // payloads are limited to 8000 bytes
    private static final int MAX_PAYLOAD_LENGTH = 7_900;
    private static final int MAX_BATCH_SIZE = 10_000;
    private static final String NOTIFY = "SELECT pg_notify('" + PostgresDialect.CHANNEL + "', ?)";

    private final DataSource dataSource;
    private final String instanceId;
    private final BlockingQueue<Long> queue = new LinkedBlockingQueue<>();
    private final Thread thread;
    private volatile boolean closed;

    /**
     * @param instanceId identifies this process in the notifications
     */
    PostgresNotifier(DataSource dataSource, String instanceId) {
        this.dataSource = dataSource;
        this.instanceId = instanceId;
        this.thread = new Thread(this::run, "nostr-store-notifier");
        this.thread.setDaemon(true);
        this.thread.start();
    }

    /**
     * @param seq an event of a committed transaction
     */
    void stored(long seq) {
        if (!closed) {
            queue.add(seq);
        }
    }

    private void run() {
        List<Long> seqs = new ArrayList<>();
        while (!closed || !queue.isEmpty()) {
            try {
                Long first = queue.poll(100, TimeUnit.MILLISECONDS);
                if (first == null) {
                    continue;
                }
                seqs.add(first);
                queue.drainTo(seqs, MAX_BATCH_SIZE - 1);
                send(seqs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (SQLException | RuntimeException e) {
                // other processes miss these events as live events, they still find them with queries
                log.warn("Could not announce {} stored events: {}", seqs.size(), e.getMessage());
            } finally {
                seqs.clear();
            }
        }
    }

    private void send(List<Long> seqs) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement notify = connection.prepareStatement(NOTIFY)) {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(true);
            try {
                List<String> payloads = new ArrayList<>();
                payloads(instanceId, seqs, (payload, ignored) -> payloads.add(payload));
                for (String payload : payloads) {
                    notify.setString(1, payload);
                    notify.execute();
                }
            } finally {
                connection.setAutoCommit(autoCommit);
            }
        }
    }

    /**
     * Payloads are {@code <instance>:<seq>,<seq>,...}, split if too long.
     */
    static void payloads(String instanceId, List<Long> seqs, BiConsumer<String, Integer> consumer) {
        StringBuilder payload = new StringBuilder(instanceId).append(':');
        int count = 0;
        for (long seq : seqs) {
            String value = Long.toString(seq);
            if (count > 0 && payload.length() + value.length() + 1 > MAX_PAYLOAD_LENGTH) {
                consumer.accept(payload.toString(), count);
                payload.setLength(instanceId.length() + 1);
                count = 0;
            }
            if (count++ > 0) {
                payload.append(',');
            }
            payload.append(value);
        }
        if (count > 0) {
            consumer.accept(payload.toString(), count);
        }
    }

    /**
     * Sends what is left, then stops.
     */
    @Override
    public void close() {
        closed = true;
        try {
            thread.join(5_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        thread.interrupt();
    }
}
