package org.tbk.nostr.relay;

import lombok.extern.slf4j.Slf4j;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;

import static java.util.Objects.requireNonNull;

/**
 * Sends the messages of a single websocket session, one after another, in the order they have been enqueued.
 *
 * <p>Websocket sessions do not support concurrent writes (e.g. Tomcat throws {@code IllegalStateException} and the
 * session is closed). Messages are hence enqueued and sent by a single thread per session, so that threads
 * enqueueing messages for other sessions (e.g. passing a live event on to subscribers) are never blocked by a slow
 * client:
 * <ul>
 *     <li>The thread handling a message of the session itself ("owner", e.g. sending the stored events of a
 *     {@code REQ}) waits while more than {@code ownerBufferSizeLimit} characters are buffered: the memory needed for
 *     large results is bounded.</li>
 *     <li>Other threads never wait: if more than {@code bufferSizeLimit} characters are buffered, the client is too
 *     slow and the session is closed.</li>
 *     <li>If no message can be sent within {@code sendTimeLimit} while a thread is waiting, the session is closed.</li>
 * </ul>
 * Closing a session because of the limits above never blocks the calling thread: the session is closed by another
 * thread, as closing might block while a message is being sent (e.g. to a client not reading at all).
 *
 * <p>Messages are sent (and sessions closed) by pooled platform threads, not by virtual threads: websocket containers
 * block in {@code synchronized} code while writing (e.g. Tomcat), which pins the carrier thread of a virtual thread
 * (before Java 24). A few clients not reading would otherwise stall all virtual threads, i.e. all other sessions.
 */
@Slf4j
final class SessionSender {

    static final int DEFAULT_OWNER_BUFFER_SIZE_LIMIT = 1024 * 1024;

    static final int DEFAULT_BUFFER_SIZE_LIMIT = 4 * 1024 * 1024;

    static final Duration DEFAULT_SEND_TIME_LIMIT = Duration.ofSeconds(30);

    private static final String ATTRIBUTE_NAME = SessionSender.class.getName();

    private static final AtomicLong THREAD_COUNTER = new AtomicLong();

    // threads are only kept while messages are being sent (and reused for a while afterwards)
    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "nostr-session-sender-" + THREAD_COUNTER.incrementAndGet());
        thread.setDaemon(true);
        return thread;
    });

    private static final CloseStatus TOO_SLOW = CloseStatus.POLICY_VIOLATION.withReason("Client is too slow.");

    private final WebSocketSession session;

    private final int ownerBufferSizeLimit;

    private final int bufferSizeLimit;

    private final long sendTimeLimitNanos;

    private final ReentrantLock lock = new ReentrantLock();

    // signalled whenever a message has been sent, or the sender has been closed
    private final Condition progress = lock.newCondition();

    private final Queue<WebSocketMessage<?>> queue = new ArrayDeque<>();

    private long bufferedSize;

    // number of messages enqueued and sent (or discarded) so far
    private long enqueuedCount;

    private long sentCount;

    private boolean draining;

    private boolean closed;

    SessionSender(WebSocketSession session, int ownerBufferSizeLimit, int bufferSizeLimit, Duration sendTimeLimit) {
        this.session = requireNonNull(session);
        this.ownerBufferSizeLimit = ownerBufferSizeLimit;
        this.bufferSizeLimit = bufferSizeLimit;
        this.sendTimeLimitNanos = sendTimeLimit.toNanos();
    }

    /**
     * Returns the sender of the given session (shared by all wrappers of the session).
     */
    static SessionSender of(WebSocketSession session) {
        Map<String, Object> attributes = session.getAttributes();
        synchronized (attributes) {
            return (SessionSender) attributes.computeIfAbsent(ATTRIBUTE_NAME, key -> new SessionSender(session,
                    DEFAULT_OWNER_BUFFER_SIZE_LIMIT, DEFAULT_BUFFER_SIZE_LIMIT, DEFAULT_SEND_TIME_LIMIT));
        }
    }

    /**
     * Enqueues a message on behalf of the session itself: waits while the buffer is full.
     *
     * @return {@code false} if the message has not been enqueued, as the session is closed
     */
    boolean enqueueAsOwner(WebSocketMessage<?> message) {
        lock.lock();
        try {
            if (!awaitWhile(() -> bufferedSize >= ownerBufferSizeLimit)) {
                return false;
            }
            enqueue(message);
            return true;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Enqueues a message on behalf of another session (e.g. a live event): never waits.
     *
     * @throws IOException if the session is closed, or has been closed, as the client is too slow
     */
    void enqueue(WebSocketMessage<?> message, boolean owner) throws IOException {
        if (owner) {
            if (!enqueueAsOwner(message)) {
                throw new IOException("Session is closed: %s".formatted(session.getId()));
            }
            return;
        }
        lock.lock();
        try {
            if (closed) {
                throw new IOException("Session is closed: %s".formatted(session.getId()));
            }
            if (bufferedSize > 0 && bufferedSize + size(message) > bufferSizeLimit) {
                log.debug("Closing session {}: client is too slow (buffer size limit exceeded)", session.getId());
                terminate(TOO_SLOW);
                throw new IOException("Client is too slow: %s".formatted(session.getId()));
            }
            enqueue(message);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Waits till all messages enqueued so far have been sent (but not for messages enqueued meanwhile).
     *
     * @return {@code false} if not all messages have been sent, as the session is closed
     */
    boolean flush() {
        lock.lock();
        try {
            long target = enqueuedCount;
            return awaitWhile(() -> sentCount < target);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Sends all enqueued messages, then closes the session.
     */
    void close(CloseStatus status) throws IOException {
        flush();
        lock.lock();
        try {
            closed = true;
            progress.signalAll();
        } finally {
            lock.unlock();
        }
        session.close(status);
    }

    /**
     * Discards all enqueued messages, e.g. after the session has been closed.
     */
    void discard() {
        lock.lock();
        try {
            closed = true;
            sentCount += queue.size();
            queue.clear();
            bufferedSize = 0;
            progress.signalAll();
        } finally {
            lock.unlock();
        }
    }

    // visible for testing
    long bufferedSize() {
        lock.lock();
        try {
            return bufferedSize;
        } finally {
            lock.unlock();
        }
    }

    /**
     * Must be called while holding the lock. Waits while the condition holds and messages are being sent.
     *
     * @return {@code false} if the sender is (or has been) closed
     */
    private boolean awaitWhile(BooleanSupplier condition) {
        boolean interrupted = false;
        try {
            long remaining = sendTimeLimitNanos;
            while (!closed && condition.getAsBoolean()) {
                if (remaining <= 0) {
                    log.debug("Closing session {}: no message could be sent within the time limit", session.getId());
                    terminate(TOO_SLOW);
                    return false;
                }
                long sentBefore = sentCount;
                try {
                    remaining = progress.awaitNanos(remaining);
                } catch (InterruptedException e) {
                    interrupted = true;
                }
                if (sentCount > sentBefore) {
                    // a message has been sent: restart the timer
                    remaining = sendTimeLimitNanos;
                }
            }
            return !closed;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // must be called while holding the lock
    private void enqueue(WebSocketMessage<?> message) {
        queue.add(message);
        enqueuedCount++;
        bufferedSize += size(message);
        if (!draining) {
            draining = true;
            EXECUTOR.execute(this::drain);
        }
    }

    private void drain() {
        while (true) {
            WebSocketMessage<?> message;
            lock.lock();
            try {
                message = queue.poll();
                if (message == null || closed) {
                    draining = false;
                    progress.signalAll();
                    return;
                }
            } finally {
                lock.unlock();
            }

            try {
                session.sendMessage(message);
            } catch (Exception e) {
                log.debug("Closing session {}: error while sending message: {}", session.getId(), e.getMessage());
                lock.lock();
                try {
                    // closed before draining is reset: no other drain thread must be started for the failed session
                    terminate(CloseStatus.SESSION_NOT_RELIABLE);
                    draining = false;
                } finally {
                    lock.unlock();
                }
                return;
            }

            lock.lock();
            try {
                if (!closed) {
                    // otherwise, already reset by discard()
                    bufferedSize -= size(message);
                    sentCount++;
                }
                progress.signalAll();
            } finally {
                lock.unlock();
            }
        }
    }

    /**
     * Discards all enqueued messages and closes the session without blocking the calling thread (e.g. a session of a
     * client not responding anymore).
     */
    void abort(CloseStatus status) {
        lock.lock();
        try {
            if (!closed) {
                terminate(status);
            }
        } finally {
            lock.unlock();
        }
    }

    // the number of characters of text messages (as sent), the number of bytes otherwise
    private static int size(WebSocketMessage<?> message) {
        return message instanceof TextMessage textMessage ? textMessage.getPayload().length() : message.getPayloadLength();
    }

    // discards all enqueued messages and closes the session without blocking the calling thread
    private void terminate(CloseStatus status) {
        discard();
        EXECUTOR.execute(() -> {
            try {
                session.close(status);
            } catch (Exception e) {
                log.debug("Error while closing session {}: {}", session.getId(), e.getMessage());
            }
        });
    }
}
