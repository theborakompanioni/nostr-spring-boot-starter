package org.tbk.nostr.relay;

import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.PingMessage;
import org.springframework.web.socket.WebSocketSession;

import java.time.Duration;
import java.util.HashMap;
import java.util.concurrent.atomic.AtomicLong;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

class SessionKeepAliveTest {

    private static final Duration PING_INTERVAL = Duration.ofSeconds(30);

    private static final Duration IDLE_TIMEOUT = Duration.ofSeconds(60);

    private final AtomicLong now = new AtomicLong();

    private final SessionKeepAlive sut = new SessionKeepAlive(PING_INTERVAL, IDLE_TIMEOUT, now::get, false);

    private static WebSocketSession session() {
        WebSocketSession session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn("session0");
        when(session.isOpen()).thenReturn(true);
        when(session.getAttributes()).thenReturn(new HashMap<>());
        return session;
    }

    private void advance(Duration duration) {
        now.addAndGet(duration.toNanos());
    }

    @Test
    void itShouldValidateArguments() {
        assertThrows(IllegalArgumentException.class, () -> new SessionKeepAlive(Duration.ZERO, IDLE_TIMEOUT));
        assertThrows(IllegalArgumentException.class, () -> new SessionKeepAlive(PING_INTERVAL, PING_INTERVAL));
    }

    @Test
    void itShouldCheckOftenEnough() {
        assertThat(sut.getCheckInterval(), is(Duration.ofSeconds(15)));
        assertThat(new SessionKeepAlive(Duration.ofSeconds(50), Duration.ofSeconds(60), now::get, false).getCheckInterval(),
                is(Duration.ofSeconds(5)));
    }

    @Test
    void itShouldPingIdleSessionOnce() throws Exception {
        WebSocketSession session = session();
        sut.register(session);

        advance(PING_INTERVAL.minusSeconds(1));
        sut.check();
        verify(session, after(200).never()).sendMessage(any());

        advance(Duration.ofSeconds(1));
        sut.check();
        sut.check();
        verify(session, timeout(1_000).times(1)).sendMessage(any(PingMessage.class));
        verify(session, never()).close(any());
    }

    @Test
    void itShouldNotCloseSessionRespondingToPings() throws Exception {
        WebSocketSession session = session();
        sut.register(session);

        for (int i = 0; i < 5; i++) {
            advance(PING_INTERVAL);
            sut.check();
            advance(Duration.ofSeconds(1));
            // pong
            sut.touch(session);
        }

        verify(session, timeout(1_000).times(5)).sendMessage(any(PingMessage.class));
        verify(session, after(200).never()).close(any());
    }

    @Test
    void itShouldCloseIdleSession() throws Exception {
        WebSocketSession session = session();
        sut.register(session);

        advance(PING_INTERVAL);
        sut.check();
        advance(IDLE_TIMEOUT.minus(PING_INTERVAL));
        sut.check();

        verify(session, timeout(1_000)).close(argThat((CloseStatus status) -> status.getCode() == CloseStatus.GOING_AWAY.getCode()));

        // not checked anymore
        sut.check();
        verify(session, after(200).times(1)).close(any());
    }

    @Test
    void itShouldNotCloseSessionWhileHandlingItsMessage() throws Exception {
        WebSocketSession session = session();
        sut.register(session);

        sut.handling(session);
        advance(IDLE_TIMEOUT.multipliedBy(2));
        sut.check();
        verify(session, after(200).never()).close(any());
        verify(session, never()).sendMessage(any());

        sut.handled(session);
        advance(PING_INTERVAL);
        sut.check();
        verify(session, timeout(1_000).times(1)).sendMessage(any(PingMessage.class));
        verify(session, never()).close(any());
    }

    @Test
    void itShouldIgnoreUnregisteredSessions() throws Exception {
        WebSocketSession session = session();
        sut.register(session);
        sut.unregister(session);

        advance(IDLE_TIMEOUT);
        sut.check();
        sut.touch(session);

        verify(session, after(200).never()).sendMessage(any());
        verify(session, never()).close(any());
    }
}
