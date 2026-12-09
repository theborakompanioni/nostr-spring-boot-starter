package org.tbk.nostr.relay;

import lombok.extern.slf4j.Slf4j;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.PingMessage;
import org.springframework.web.socket.WebSocketSession;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

import static java.util.Objects.requireNonNull;

/**
 * Keeps websocket sessions alive and closes sessions of clients not responding anymore.
 *
 * <p>A session is idle if nothing has been received from the client (messages or pongs). Idle sessions are sent a
 * ping after {@code pingInterval}, i.e. connections are not closed by proxies because of inactivity (e.g. nginx
 * closes connections after 60 seconds by default), and are closed after {@code idleTimeout} (e.g. clients that went
 * away without closing the connection).
 */
@Slf4j
public final class SessionKeepAlive implements AutoCloseable {

    private static final CloseStatus IDLE_TIMEOUT = CloseStatus.GOING_AWAY.withReason("Idle timeout.");

    private static final Duration MIN_CHECK_INTERVAL = Duration.ofMillis(100);

    private final long pingIntervalNanos;

    private final long idleTimeoutNanos;

    private final Duration checkInterval;

    private final LongSupplier nanoTime;

    private final Map<WebSocketSession, State> sessions = new ConcurrentHashMap<>();

    private final ScheduledExecutorService scheduler;

    private static final class State {
        private volatile long lastActivity;
        private volatile boolean pinged;
        // the container does not deliver pongs while a message of the session is being handled
        private volatile boolean handling;

        State(long now) {
            this.lastActivity = now;
        }
    }

    /**
     * @param pingInterval the duration a session must be idle before it is sent a ping
     * @param idleTimeout  the duration a session must be idle before it is closed (greater than {@code pingInterval})
     */
    public SessionKeepAlive(Duration pingInterval, Duration idleTimeout) {
        this(pingInterval, idleTimeout, System::nanoTime, true);
    }

    // visible for testing
    SessionKeepAlive(Duration pingInterval, Duration idleTimeout, LongSupplier nanoTime, boolean schedule) {
        if (pingInterval.isNegative() || pingInterval.isZero()) {
            throw new IllegalArgumentException("'pingInterval' must be greater than zero");
        }
        if (idleTimeout.compareTo(pingInterval) <= 0) {
            throw new IllegalArgumentException("'idleTimeout' must be greater than 'pingInterval'");
        }
        this.pingIntervalNanos = pingInterval.toNanos();
        this.idleTimeoutNanos = idleTimeout.toNanos();
        this.nanoTime = requireNonNull(nanoTime);

        // check often enough to send a ping (and close the session) close to the intended time
        Duration interval = pingInterval.compareTo(idleTimeout.minus(pingInterval)) < 0
                ? pingInterval
                : idleTimeout.minus(pingInterval);
        Duration half = interval.dividedBy(2);
        this.checkInterval = half.compareTo(MIN_CHECK_INTERVAL) < 0 ? MIN_CHECK_INTERVAL : half;

        if (schedule) {
            this.scheduler = Executors.newSingleThreadScheduledExecutor(runnable -> {
                Thread thread = new Thread(runnable, "nostr-session-keep-alive");
                thread.setDaemon(true);
                return thread;
            });
            long periodNanos = checkInterval.toNanos();
            this.scheduler.scheduleAtFixedRate(this::safeCheck, periodNanos, periodNanos, TimeUnit.NANOSECONDS);
        } else {
            this.scheduler = null;
        }
    }

    // visible for testing
    Duration getCheckInterval() {
        return checkInterval;
    }

    void register(WebSocketSession session) {
        sessions.put(session, new State(nanoTime.getAsLong()));
    }

    void unregister(WebSocketSession session) {
        sessions.remove(session);
    }

    /**
     * Must be called whenever something has been received from the client.
     */
    void touch(WebSocketSession session) {
        State state = sessions.get(session);
        if (state != null) {
            state.lastActivity = nanoTime.getAsLong();
            state.pinged = false;
        }
    }

    /**
     * Must be called when a message of the client is about to be handled: the session is not idle till
     * {@link #handled} has been called.
     */
    void handling(WebSocketSession session) {
        State state = sessions.get(session);
        if (state != null) {
            state.handling = true;
            touch(session);
        }
    }

    void handled(WebSocketSession session) {
        State state = sessions.get(session);
        if (state != null) {
            touch(session);
            state.handling = false;
        }
    }

    private void safeCheck() {
        try {
            check();
        } catch (Exception e) {
            // must not end the scheduled execution
            log.warn("Error while checking idle sessions: {}", e.getMessage());
        }
    }

    // visible for testing
    void check() {
        long now = nanoTime.getAsLong();
        sessions.forEach((session, state) -> {
            if (state.handling) {
                return;
            }
            long idle = now - state.lastActivity;
            if (idle >= idleTimeoutNanos) {
                log.debug("Closing session {}: idle timeout", session.getId());
                sessions.remove(session, state);
                SessionSender.of(session).abort(IDLE_TIMEOUT);
            } else if (idle >= pingIntervalNanos && !state.pinged) {
                state.pinged = true;
                try {
                    SessionSender.of(session).enqueue(new PingMessage(), false);
                } catch (Exception e) {
                    // the session is closed (or has been closed, as the client is too slow)
                    log.debug("Cannot send ping to session {}: {}", session.getId(), e.getMessage());
                    sessions.remove(session, state);
                }
            }
        });
    }

    @Override
    public void close() {
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        sessions.clear();
    }
}
