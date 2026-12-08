package org.tbk.nostr.relay;

import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.tbk.nostr.proto.NoticeResponse;
import org.tbk.nostr.proto.Response;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class WebSocketSessionWrapperTest {

    private static Response notice(String message) {
        return Response.newBuilder().setNotice(NoticeResponse.newBuilder().setMessage(message).build()).build();
    }

    private static WebSocketSession session(Map<String, Object> attributes) {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn("session0");
        when(session.getAttributes()).thenReturn(attributes);
        return session;
    }

    // websocket sessions do not support concurrent writes (e.g. tomcat throws "TEXT_FULL_WRITING" and closes the
    // session): live events must not be sent while the responses of a REQ are sent - also not via another wrapper
    // of the same session (a wrapper is created per message).
    @Test
    void itShouldNotSendMessagesConcurrently() throws Exception {
        AtomicInteger activeSends = new AtomicInteger();
        AtomicInteger maxActiveSends = new AtomicInteger();
        List<String> sent = new CopyOnWriteArrayList<>();

        WebSocketSession session = session(new ConcurrentHashMap<>());
        doAnswer(invocation -> {
            int active = activeSends.incrementAndGet();
            maxActiveSends.accumulateAndGet(active, Math::max);
            Thread.sleep(0, 100_000);
            activeSends.decrementAndGet();
            sent.add(invocation.<TextMessage>getArgument(0).getPayload());
            return null;
        }).when(session).sendMessage(any());

        NostrWebSocketHandlerDispatcher.WebSocketSessionWrapper requestWrapper = new NostrWebSocketHandlerDispatcher.WebSocketSessionWrapper(session);
        NostrWebSocketHandlerDispatcher.WebSocketSessionWrapper liveWrapper = new NostrWebSocketHandlerDispatcher.WebSocketSessionWrapper(session);

        int count = 500;
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(3);
        try {
            Future<?> request = executor.submit(() -> {
                start.await();
                for (int i = 0; i < count; i++) {
                    requestWrapper.queueResponse(notice("stored " + i));
                }
                requestWrapper.tryFlushMessageBuffer();
                return null;
            });
            Future<?> live0 = executor.submit(() -> {
                start.await();
                for (int i = 0; i < count; i++) {
                    liveWrapper.sendResponseImmediately(notice("live0 " + i));
                }
                return null;
            });
            Future<?> live1 = executor.submit(() -> {
                start.await();
                for (int i = 0; i < count; i++) {
                    requestWrapper.sendResponseImmediately(notice("live1 " + i));
                }
                return null;
            });
            start.countDown();
            request.get(30, TimeUnit.SECONDS);
            live0.get(30, TimeUnit.SECONDS);
            live1.get(30, TimeUnit.SECONDS);
            requestWrapper.tryFlushMessageBuffer();
        } finally {
            executor.shutdownNow();
        }

        assertThat(sent, hasSize(3 * count));
        assertThat(maxActiveSends.get(), is(1));

        // messages are sent in the order they have been enqueued (per thread)
        List<String> stored = sent.stream().filter(it -> it.contains("stored ")).toList();
        for (int i = 0; i < count; i++) {
            assertThat(stored.get(i), containsString("\"stored " + i + "\""));
        }
    }

    @Test
    void itShouldSendAllResponsesBeforeFlushReturns() throws Exception {
        List<String> sent = new CopyOnWriteArrayList<>();
        WebSocketSession session = session(new ConcurrentHashMap<>());
        doAnswer(invocation -> sent.add(invocation.<TextMessage>getArgument(0).getPayload())).when(session).sendMessage(any());

        NostrWebSocketHandlerDispatcher.WebSocketSessionWrapper wrapper = new NostrWebSocketHandlerDispatcher.WebSocketSessionWrapper(session);
        for (int i = 0; i < 100; i++) {
            assertThat(wrapper.queueResponse(notice("" + i)), is(true));
        }
        wrapper.tryFlushMessageBuffer();

        assertThat(sent, hasSize(100));
    }

    // a publisher passing an event on to subscribers must not be blocked by a slow subscriber (e.g. one receiving a
    // large result of a REQ, or not reading at all)
    @Test
    void itShouldNotBlockOtherThreadsWhileClientIsSlow() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        WebSocketSession session = session(new ConcurrentHashMap<>());
        doAnswer(invocation -> {
            release.await();
            return null;
        }).when(session).sendMessage(any());

        SessionSender sender = new SessionSender(session, 1_000_000, 10_000_000, Duration.ofSeconds(30));
        NostrWebSocketHandlerDispatcher.WebSocketSessionWrapper wrapper = new NostrWebSocketHandlerDispatcher.WebSocketSessionWrapper(session, sender);
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
                for (int i = 0; i < 1_000; i++) {
                    wrapper.sendResponseImmediately(notice("live " + i));
                }
            });
        } finally {
            release.countDown();
        }
        assertThat(sender.flush(), is(true));
        verify(session, times(1_000)).sendMessage(any());
    }

    // the memory needed for large results (e.g. many stored events of a REQ) is bounded: the thread handling the
    // message waits while the client cannot keep up
    @Test
    void itShouldLetOwnerWaitWhileBufferIsFull() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        WebSocketSession session = session(new ConcurrentHashMap<>());
        doAnswer(invocation -> {
            release.await();
            return null;
        }).when(session).sendMessage(any());

        int ownerLimit = 10_000;
        SessionSender sender = new SessionSender(session, ownerLimit, 100_000, Duration.ofSeconds(30));
        TextMessage message = new TextMessage("x".repeat(1_000));

        Thread owner = Thread.ofPlatform().start(() -> {
            for (int i = 0; i < 100; i++) {
                sender.enqueueAsOwner(message);
            }
        });
        try {
            Thread.sleep(500);
            assertThat("owner waits", owner.isAlive(), is(true));
            assertThat(sender.bufferedSize(), is(lessThanOrEqualTo((long) ownerLimit + message.getPayload().length())));
        } finally {
            release.countDown();
        }
        assertThat(owner.join(Duration.ofSeconds(10)), is(true));
        assertThat(sender.flush(), is(true));
        verify(session, times(100)).sendMessage(any());
    }

    @Test
    void itShouldCloseSessionOfTooSlowClient() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        WebSocketSession session = session(new ConcurrentHashMap<>());
        doAnswer(invocation -> {
            release.await();
            return null;
        }).when(session).sendMessage(any());

        SessionSender sender = new SessionSender(session, 1_000, 10_000, Duration.ofSeconds(30));
        NostrWebSocketHandlerDispatcher.WebSocketSessionWrapper wrapper = new NostrWebSocketHandlerDispatcher.WebSocketSessionWrapper(session, sender);
        try {
            assertThrows(IOException.class, () -> {
                for (int i = 0; i < 1_000; i++) {
                    wrapper.sendResponseImmediately(notice("x".repeat(100)));
                }
            });
            verify(session, timeout(5_000)).close(argThat((CloseStatus it) -> it.getCode() == CloseStatus.POLICY_VIOLATION.getCode()));

            // the session is closed: further messages are refused
            assertThrows(IOException.class, () -> wrapper.sendResponseImmediately(notice("too late")));
            assertThat(sender.enqueueAsOwner(new TextMessage("too late")), is(false));
        } finally {
            release.countDown();
        }
    }

    @Test
    void itShouldCloseSessionIfNoMessageCanBeSentWithinTimeLimit() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        WebSocketSession session = session(new ConcurrentHashMap<>());
        doAnswer(invocation -> {
            release.await();
            return null;
        }).when(session).sendMessage(any());

        SessionSender sender = new SessionSender(session, 1_000_000, 10_000_000, Duration.ofMillis(200));
        try {
            assertThat(sender.enqueueAsOwner(new TextMessage("never sent")), is(true));
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertThat(sender.flush(), is(false)));
            verify(session, timeout(5_000)).close(any());
        } finally {
            release.countDown();
        }
    }

    // flushing waits for the messages enqueued before, but not for messages enqueued meanwhile (e.g. live events of a
    // subscription with constant traffic): otherwise, it might never return
    @Test
    void itShouldNotWaitForMessagesEnqueuedWhileFlushing() throws Exception {
        CountDownLatch releaseFirst = new CountDownLatch(1);
        CountDownLatch neverReleased = new CountDownLatch(1);
        WebSocketSession session = session(new ConcurrentHashMap<>());
        doAnswer(invocation -> {
            String payload = invocation.<TextMessage>getArgument(0).getPayload();
            (payload.equals("first") ? releaseFirst : neverReleased).await();
            return null;
        }).when(session).sendMessage(any());

        SessionSender sender = new SessionSender(session, 1_000_000, 10_000_000, Duration.ofSeconds(30));
        try {
            assertThat(sender.enqueueAsOwner(new TextMessage("first")), is(true));
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                Future<Boolean> flush = executor.submit(sender::flush);
                Thread.sleep(100);
                sender.enqueue(new TextMessage("enqueued while flushing"), false);
                releaseFirst.countDown();

                assertThat(flush.get(5, TimeUnit.SECONDS), is(true));
            } finally {
                executor.shutdownNow();
            }
        } finally {
            neverReleased.countDown();
        }
    }

    // a client is not too slow, as long as messages are sent - even if the buffer does not shrink as other messages
    // are enqueued at the same rate (e.g. live events)
    @Test
    void itShouldNotCloseSessionWhileMessagesAreSent() throws Exception {
        AtomicInteger sends = new AtomicInteger();
        WebSocketSession session = session(new ConcurrentHashMap<>());
        SessionSender sender = new SessionSender(session, 1_000_000, 10_000_000, Duration.ofMillis(200));
        doAnswer(invocation -> {
            Thread.sleep(50);
            if (sends.incrementAndGet() <= 20) {
                // replaces the message just sent: the buffer size stays the same
                sender.enqueue(new TextMessage("live"), false);
            }
            return null;
        }).when(session).sendMessage(any());

        for (int i = 0; i < 10; i++) {
            assertThat(sender.enqueueAsOwner(new TextMessage("live")), is(true));
        }
        // takes ~500ms (10 messages, 50ms each), i.e. longer than the send time limit
        assertThat(sender.flush(), is(true));
        verify(session, never()).close(any());
    }

    // closing might block (e.g. tomcat waits for the message currently being sent): a publisher must not wait for it
    @Test
    void itShouldNotBlockCallerWhileClosingSessionOfTooSlowClient() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        WebSocketSession session = session(new ConcurrentHashMap<>());
        doAnswer(invocation -> {
            release.await();
            return null;
        }).when(session).sendMessage(any());
        doAnswer(invocation -> {
            release.await();
            return null;
        }).when(session).close(any());

        SessionSender sender = new SessionSender(session, 1_000, 10_000, Duration.ofSeconds(30));
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> assertThrows(IOException.class, () -> {
                for (int i = 0; i < 1_000; i++) {
                    sender.enqueue(new TextMessage("x".repeat(100)), false);
                }
            }));
            verify(session, timeout(5_000)).close(argThat((CloseStatus it) -> it.getCode() == CloseStatus.POLICY_VIOLATION.getCode()));
        } finally {
            release.countDown();
        }
    }

    @Test
    void itShouldCloseSessionOnSendErrors() throws Exception {
        WebSocketSession session = session(new ConcurrentHashMap<>());
        doThrow(new IOException("broken pipe")).when(session).sendMessage(any());

        SessionSender sender = new SessionSender(session, 1_000_000, 10_000_000, Duration.ofSeconds(30));
        assertThat(sender.enqueueAsOwner(new TextMessage("fails")), is(true));
        assertThat(sender.flush(), is(false));
        verify(session, timeout(5_000)).close(CloseStatus.SESSION_NOT_RELIABLE);
    }
}
