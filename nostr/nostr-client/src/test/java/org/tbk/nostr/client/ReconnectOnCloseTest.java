package org.tbk.nostr.client;

import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReconnectOnCloseTest {

    @Test
    void itShouldReconnectWithConfiguredDelay() {
        List<Duration> delays = reconnectDelays(1);

        new ReconnectOnClose(Duration.ofMillis(10), Duration.ofSeconds(1)).doOnClose(service, CloseStatus.GOING_AWAY);

        assertThat(delays, contains(Duration.ofMillis(10)));
    }

    @Test
    void itShouldDoubleDelayOnFailedReconnectsUpToMaxDelay() {
        List<Duration> delays = reconnectDelays(5);

        new ReconnectOnClose(Duration.ofMillis(10), Duration.ofMillis(50)).doOnClose(service, CloseStatus.GOING_AWAY);

        assertThat(delays, contains(
                Duration.ofMillis(10),
                Duration.ofMillis(20),
                Duration.ofMillis(40),
                Duration.ofMillis(50),
                Duration.ofMillis(50)
        ));
    }

    @Test
    void itShouldNotRetryWhenReconnectIsDeclined() {
        List<Duration> delays = new CopyOnWriteArrayList<>();
        when(service.reconnect(any())).thenAnswer(it -> {
            delays.add(it.getArgument(0));
            return Mono.just(false);
        });

        new ReconnectOnClose(Duration.ofMillis(10)).doOnClose(service, CloseStatus.GOING_AWAY);

        assertThat(delays, contains(Duration.ofMillis(10)));
    }

    private final NostrClientService service = mock(NostrClientService.class);

    /**
     * Lets the first {@code attempts - 1} reconnects fail and the last one succeed; returns the requested delays.
     */
    private List<Duration> reconnectDelays(int attempts) {
        List<Duration> delays = new CopyOnWriteArrayList<>();
        when(service.reconnect(any())).thenAnswer(it -> {
            delays.add(it.getArgument(0));
            return delays.size() < attempts
                    ? Mono.error(new IllegalStateException("Connection refused"))
                    : Mono.just(true);
        });
        return delays;
    }
}
