package org.tbk.nostr.store.postgres;

import org.postgresql.PGConnection;
import org.postgresql.PGNotification;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.tbk.nostr.store.StoredEvent;
import org.tbk.nostr.store.internal.Sql;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Receives the events other processes stored in the same database: listens on a dedicated connection, fetches the
 * notified events and passes them on.
 *
 * <p>Notifications are lost while the listener is disconnected. After reconnecting, it reads the events after
 * {@code last seen seq - window}; the window covers transactions that were still open when the connection dropped.
 */
public final class PostgresLiveDelivery implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(PostgresLiveDelivery.class);

    private static final int POLL_TIMEOUT_MS = 500;
    private static final long KEEP_ALIVE_INTERVAL_MS = 10_000;
    private static final int CATCH_UP_PAGE_SIZE = 1_000;

    private static final String BY_SEQS = "SELECT " + Sql.EVENT_COLUMNS + " FROM nostr_store_event WHERE seq = ANY(?::bigint[]) ORDER BY seq";
    private static final String AFTER_SEQ = "SELECT " + Sql.EVENT_COLUMNS + " FROM nostr_store_event WHERE seq > ? ORDER BY seq LIMIT " + CATCH_UP_PAGE_SIZE;
    private static final String SEQS_IN_WINDOW = """
            SELECT seq FROM nostr_store_event
            WHERE seq >= (SELECT coalesce(max(seq), -1) FROM nostr_store_event) - ?
            ORDER BY seq""";

    private final Callable<Connection> connectionFactory;
    private final String instanceId;
    private final int catchUpWindow;
    private final long reconnectDelayMs;
    private final int timeoutMs;
    private final LongSupplier clock;
    private final Consumer<StoredEvent> consumer;
    private final Thread thread;

    // seqs already passed on (or stored by this process), to drop them when catching up
    private final LinkedHashSet<Long> delivered = new LinkedHashSet<>();
    private final int deliveredCapacity;
    private long lastSeenSeq = -1;

    private volatile boolean closed;
    private volatile boolean connected;
    private volatile int backendPid;

    /**
     * @param connectionFactory opens the dedicated listener connection (not from a transaction-mode pooler)
     * @param instanceId        identifies this process: its own notifications are skipped
     * @param catchUpWindow     how many seqs before the last seen one are read again after a reconnect
     * @param timeoutMs         how long to wait for an answer of the database before reconnecting, zero for no limit
     * @param clock             the current time in unix seconds
     * @param consumer          receives the events stored by other processes
     */
    public PostgresLiveDelivery(Callable<Connection> connectionFactory, String instanceId, int catchUpWindow,
                                long reconnectDelayMs, int timeoutMs, LongSupplier clock, Consumer<StoredEvent> consumer) {
        this.connectionFactory = connectionFactory;
        this.instanceId = instanceId;
        this.catchUpWindow = catchUpWindow;
        this.reconnectDelayMs = reconnectDelayMs;
        this.timeoutMs = timeoutMs;
        this.clock = clock;
        this.consumer = consumer;
        this.deliveredCapacity = Math.max(4 * catchUpWindow, 10_000);
        this.thread = new Thread(this::run, "nostr-store-postgres-listener");
        this.thread.setDaemon(true);
    }

    public void start() {
        thread.start();
    }

    public boolean isConnected() {
        return connected;
    }

    /**
     * The backend process of the listener connection, zero if not connected.
     */
    public int backendPid() {
        return connected ? backendPid : 0;
    }

    /**
     * Marks an event stored by this process: it has been delivered directly.
     */
    public void markLocal(long seq) {
        synchronized (delivered) {
            remember(seq);
        }
    }

    private void remember(long seq) {
        delivered.add(seq);
        if (delivered.size() > deliveredCapacity) {
            delivered.removeFirst();
        }
        lastSeenSeq = Math.max(lastSeenSeq, seq);
    }

    private void run() {
        boolean first = true;
        while (!closed) {
            try (Connection connection = connectionFactory.call()) {
                connection.setAutoCommit(true);
                // a database that stops answering without closing the connection would be waited for
                connection.setNetworkTimeout(Runnable::run, timeoutMs);
                try (Statement statement = connection.createStatement()) {
                    statement.execute("LISTEN " + PostgresDialect.CHANNEL);
                    try (ResultSet pid = statement.executeQuery("SELECT pg_backend_pid()")) {
                        pid.next();
                        backendPid = pid.getInt(1);
                    }
                }
                // listening first, then reading: nothing stored in between is missed
                if (first) {
                    initLastSeen(connection);
                    first = false;
                } else {
                    catchUp(connection);
                }
                connected = true;
                listen(connection);
            } catch (Exception e) {
                if (!closed) {
                    log.warn("Listener connection failed, reconnecting: {}", e.getMessage());
                }
            } finally {
                connected = false;
            }
            sleep(reconnectDelayMs);
        }
    }

    private void listen(Connection connection) throws SQLException {
        PGConnection pg = connection.unwrap(PGConnection.class);
        long lastActivity = System.currentTimeMillis();
        while (!closed) {
            PGNotification[] notifications = pg.getNotifications(POLL_TIMEOUT_MS);
            if (notifications != null && notifications.length > 0) {
                lastActivity = System.currentTimeMillis();
                List<Long> seqs = new ArrayList<>();
                for (PGNotification notification : notifications) {
                    parse(notification.getParameter(), seqs);
                }
                if (!seqs.isEmpty()) {
                    try (PreparedStatement select = connection.prepareStatement(BY_SEQS)) {
                        select.setArray(1, connection.createArrayOf("int8", seqs.toArray(new Long[0])));
                        deliver(read(select));
                    }
                }
            } else if (System.currentTimeMillis() - lastActivity > KEEP_ALIVE_INTERVAL_MS) {
                // a dead connection is only noticed when it is used
                try (Statement statement = connection.createStatement()) {
                    statement.execute("SELECT 1");
                }
                lastActivity = System.currentTimeMillis();
            }
        }
    }

    private void parse(String payload, List<Long> seqs) {
        int separator = payload.indexOf(':');
        if (separator < 0 || payload.substring(0, separator).equals(instanceId)) {
            return;
        }
        for (String seq : payload.substring(separator + 1).split(",")) {
            try {
                seqs.add(Long.parseLong(seq));
            } catch (NumberFormatException e) {
                log.warn("Ignoring unreadable notification: {}", payload);
                return;
            }
        }
    }

    // what is stored before this process listens is not passed on when catching up
    private void initLastSeen(Connection connection) throws SQLException {
        try (PreparedStatement select = connection.prepareStatement(SEQS_IN_WINDOW)) {
            select.setLong(1, catchUpWindow);
            try (ResultSet rows = select.executeQuery()) {
                synchronized (delivered) {
                    while (rows.next()) {
                        remember(rows.getLong(1));
                    }
                }
            }
        }
    }

    private void catchUp(Connection connection) throws SQLException {
        long from;
        synchronized (delivered) {
            from = lastSeenSeq - catchUpWindow;
        }
        // in pages: the events missed are not held in memory all at once
        try (PreparedStatement select = connection.prepareStatement(AFTER_SEQ)) {
            List<StoredEvent> page;
            do {
                select.setLong(1, from);
                page = read(select);
                deliver(page);
                if (!page.isEmpty()) {
                    from = page.getLast().seq();
                }
            } while (page.size() == CATCH_UP_PAGE_SIZE);
        }
    }

    private static List<StoredEvent> read(PreparedStatement select) throws SQLException {
        List<StoredEvent> events = new ArrayList<>();
        try (ResultSet rows = select.executeQuery()) {
            while (rows.next()) {
                long expires = rows.getLong(9);
                Long expiresAt = rows.wasNull() ? null : expires;
                events.add(new StoredEvent(rows.getLong(1), rows.getBytes(2), rows.getBytes(3), rows.getLong(4),
                        rows.getInt(5), rows.getString(6), rows.getString(7), rows.getBytes(8), expiresAt));
            }
        }
        return events;
    }

    private void deliver(List<StoredEvent> events) {
        long now = clock.getAsLong();
        for (StoredEvent event : events) {
            synchronized (delivered) {
                if (delivered.contains(event.seq())) {
                    continue;
                }
                remember(event.seq());
            }
            if (!event.isExpired(now)) {
                try {
                    consumer.accept(event);
                } catch (RuntimeException e) {
                    log.warn("Could not pass on event {}: {}", event.seq(), e.getMessage());
                }
            }
        }
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            closed = true;
        }
    }

    @Override
    public void close() {
        closed = true;
        thread.interrupt();
        try {
            thread.join(5_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
