package org.tbk.nostr.client;

import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;


import java.time.*;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.DoubleSupplier;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.argThat;

class ReconnectOnCloseTest {

    private static final DoubleSupplier fullDelay = () -> 1.0;

    private final NostrClientService service = mock(NostrClientService.class);

    private final MutableClock clock = new MutableClock();

    @Test
    void itShouldReconnectWithConfiguredDelay() {
        List<Duration> delays = reconnectDelays(1);

        handler(Duration.ofMillis(10), Duration.ofSeconds(1), fullDelay).doOnClose(service, CloseStatus.GOING_AWAY);

        assertThat(delays, contains(Duration.ofMillis(10)));
    }

    @Test
    void itShouldDoubleDelayOnFailedReconnectsUpToMaxDelay() {
        List<Duration> delays = reconnectDelays(5);

        handler(Duration.ofMillis(10), Duration.ofMillis(50), fullDelay).doOnClose(service, CloseStatus.GOING_AWAY);

        assertThat(delays, contains(
                Duration.ofMillis(10),
                Duration.ofMillis(20),
                Duration.ofMillis(40),
                Duration.ofMillis(50),
                Duration.ofMillis(50)
        ));
    }

    @Test
    void itShouldGiveUpWithLastErrorAfterMaxAttempts() {
        List<Duration> delays = reconnectDelays(Integer.MAX_VALUE);

        new ReconnectOnClose(Duration.ofMillis(10), Duration.ofMillis(50), 3, clock, fullDelay)
                .doOnClose(service, CloseStatus.GOING_AWAY);

        assertThat(delays, hasSize(3));
        verify(service).giveUp(argThat(e -> "Connection refused 3".equals(e.getMessage())));
    }

    @Test
    void itShouldCountAttemptsPerLostConnection() {
        List<Duration> delays = reconnectDelays(2);
        ReconnectOnClose sut = new ReconnectOnClose(Duration.ofMillis(10), Duration.ofMillis(50), 2, clock, fullDelay);

        sut.doOnClose(service, CloseStatus.GOING_AWAY);
        sut.doOnClose(service, CloseStatus.GOING_AWAY);

        assertThat(delays, hasSize(4));
        verify(service, never()).giveUp(any());
    }

    @Test
    void itShouldRejectNonPositiveMaxAttempts() {
        assertThrows(IllegalArgumentException.class, () -> new ReconnectOnClose(Duration.ofMillis(10), Duration.ofMillis(50), 0));
    }

    // not representable in nanoseconds (about 292 years)
    @Test
    void itShouldRejectTooLongMaxDelay() {
        assertThrows(IllegalArgumentException.class, () -> new ReconnectOnClose(Duration.ofSeconds(1), Duration.ofNanos(Long.MAX_VALUE).plusNanos(1)));
    }

    @Test
    void itShouldRejectZeroDelayAsItWouldNeverGrow() {
        assertThrows(IllegalArgumentException.class, () -> new ReconnectOnClose(Duration.ZERO, Duration.ofSeconds(1)));
    }

    @Test
    void itShouldNotRetryWhenReconnectIsDeclined() {
        List<Duration> delays = new CopyOnWriteArrayList<>();
        when(service.reconnect(any())).thenAnswer(it -> {
            delays.add(it.getArgument(0));
            return Mono.just(false);
        });

        handler(Duration.ofMillis(10), Duration.ofSeconds(1), fullDelay).doOnClose(service, CloseStatus.GOING_AWAY);

        assertThat(delays, contains(Duration.ofMillis(10)));
    }

    @Test
    void itShouldKeepBackingOffWhenConnectionIsLostSoonAfterReconnecting() {
        List<Duration> delays = reconnectDelays(1);
        ReconnectOnClose sut = handler(Duration.ofMillis(10), Duration.ofMillis(50), fullDelay);

        // the relay accepts every connection and drops it right away
        for (int i = 0; i < 5; i++) {
            sut.doOnClose(service, CloseStatus.GOING_AWAY);
            clock.advance(Duration.ofMillis(1));
        }

        assertThat(delays, contains(
                Duration.ofMillis(10),
                Duration.ofMillis(20),
                Duration.ofMillis(40),
                Duration.ofMillis(50),
                Duration.ofMillis(50)
        ));
    }

    @Test
    void itShouldResetDelayWhenConnectionHasBeenStableForMaxDelay() {
        List<Duration> delays = reconnectDelays(1);
        ReconnectOnClose sut = handler(Duration.ofMillis(10), Duration.ofMillis(50), fullDelay);

        sut.doOnClose(service, CloseStatus.GOING_AWAY);
        sut.doOnClose(service, CloseStatus.GOING_AWAY);
        clock.advance(Duration.ofMillis(50));
        sut.doOnClose(service, CloseStatus.GOING_AWAY);
        sut.doOnClose(service, CloseStatus.GOING_AWAY);

        assertThat(delays, contains(
                Duration.ofMillis(10),
                Duration.ofMillis(20),
                Duration.ofMillis(10),
                Duration.ofMillis(20)
        ));
    }

    @Test
    void itShouldNotResetDelayBeforeConnectionHasBeenStableForMaxDelay() {
        List<Duration> delays = reconnectDelays(1);
        ReconnectOnClose sut = handler(Duration.ofMillis(10), Duration.ofMillis(50), fullDelay);

        sut.doOnClose(service, CloseStatus.GOING_AWAY);
        clock.advance(Duration.ofMillis(49));
        sut.doOnClose(service, CloseStatus.GOING_AWAY);

        assertThat(delays, contains(Duration.ofMillis(10), Duration.ofMillis(20)));
    }

    @Test
    void itShouldIgnoreSuccessReportedAfterTheConnectionHasBeenLostAgain() {
        List<Duration> delays = new CopyOnWriteArrayList<>();
        List<Sinks.One<Boolean>> attempts = new CopyOnWriteArrayList<>();
        when(service.reconnect(any())).thenAnswer(it -> {
            delays.add(it.getArgument(0));
            Sinks.One<Boolean> attempt = Sinks.one();
            attempts.add(attempt);
            return attempt.asMono();
        });
        ReconnectOnClose sut = handler(Duration.ofMillis(10), Duration.ofMillis(50), fullDelay);

        sut.doOnClose(service, CloseStatus.GOING_AWAY);
        // the new connection is lost before its reconnect reports success
        sut.doOnClose(service, CloseStatus.GOING_AWAY);
        attempts.get(0).tryEmitValue(true);
        clock.advance(Duration.ofMillis(50));
        sut.doOnClose(service, CloseStatus.GOING_AWAY);

        // no connection has been stable: the delay is not reset
        assertThat(delays, contains(Duration.ofMillis(10), Duration.ofMillis(20), Duration.ofMillis(40)));
    }

    @Test
    void itShouldJitterDelaysBetweenHalfAndFullDelay() {
        List<Duration> delays = reconnectDelays(3);
        double[] jitters = {0.0, 0.5, 0.999};
        int[] next = {0};

        handler(Duration.ofMillis(100), Duration.ofSeconds(1), () -> jitters[next[0]++])
                .doOnClose(service, CloseStatus.GOING_AWAY);

        // the backoff doubles regardless of the jitter: 100ms, 200ms, 400ms
        assertThat(delays, contains(
                Duration.ofMillis(50),
                Duration.ofMillis(150),
                Duration.ofMillis(399).plusNanos(800_000)
        ));
    }

    @Test
    void itShouldJitterDelaysByDefault() {
        List<Duration> delays = reconnectDelays(1);

        IntStream.range(0, 20).forEach(i -> new ReconnectOnClose(Duration.ofSeconds(1))
                .doOnClose(service, CloseStatus.GOING_AWAY));

        assertThat(delays, everyItem(is(both(greaterThanOrEqualTo(Duration.ofMillis(500)))
                .and(lessThanOrEqualTo(Duration.ofSeconds(1))))));
        Set<Duration> distinct = delays.stream().collect(Collectors.toSet());
        assertThat(distinct.size(), greaterThan(1));
    }

    @Test
    void itShouldRejectDelayGreaterThanMaxDelay() {
        assertThrows(IllegalArgumentException.class, () -> new ReconnectOnClose(Duration.ofMinutes(3), Duration.ofMinutes(2)));
    }

    @Test
    void itShouldNotWaitLongerThanDelayIfOnlyDelayIsGiven() {
        List<Duration> delays = reconnectDelays(3);

        // the default max delay (2 minutes) is less than the delay
        new ReconnectOnClose(Duration.ofMinutes(5)).doOnClose(service, CloseStatus.GOING_AWAY);

        assertThat(delays, everyItem(lessThanOrEqualTo(Duration.ofMinutes(5))));
        assertThat(delays.get(2), greaterThanOrEqualTo(Duration.ofSeconds(150)));
    }

    private ReconnectOnClose handler(Duration delay, Duration maxDelay, DoubleSupplier jitter) {
        return new ReconnectOnClose(delay, maxDelay, clock, jitter);
    }

    /**
     * Lets the first {@code attempts - 1} reconnects (of each loop) fail and the last one succeed; returns the
     * requested delays.
     */
    private List<Duration> reconnectDelays(int attempts) {
        List<Duration> delays = new CopyOnWriteArrayList<>();
        int[] failed = {0};
        when(service.reconnect(any())).thenAnswer(it -> {
            delays.add(it.getArgument(0));
            if (failed[0] < attempts - 1) {
                failed[0]++;
                // numbered, to tell the errors of the attempts apart
                return Mono.error(new IllegalStateException("Connection refused " + delays.size()));
            }
            failed[0] = 0;
            return Mono.just(true);
        });
        return delays;
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
