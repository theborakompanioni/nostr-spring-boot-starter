package org.tbk.nostr.client;

import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.socket.CloseStatus;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;

/**
 * Reconnects with exponential backoff when the connection is lost: the delay doubles with every failed attempt, and
 * with every connection lost soon after reconnecting, up to {@code maxDelay}. It starts at {@code delay} again once a
 * connection has been stable for {@code maxDelay}. Every delay is randomized between half and the full delay, so that
 * clients do not reconnect to a relay at the same time.
 *
 * <p>Keeps the backoff of a client: use one instance per client.
 */
@Slf4j
public class ReconnectOnClose implements OnCloseHandler {

    private final Duration delay;

    private final Duration maxDelay;

    private final Clock clock;

    // in [0, 1]
    private final DoubleSupplier random;

    // guarded by this
    private Duration nextDelay;

    // guarded by this: when the last reconnect succeeded, null if the connection has been lost since
    private Instant reconnectedAt;

    public ReconnectOnClose() {
        this(Duration.ofSeconds(5));
    }

    public ReconnectOnClose(Duration delay) {
        this(delay, Duration.ofMinutes(2));
    }

    public ReconnectOnClose(Duration delay, Duration maxDelay) {
        this(delay, maxDelay, Clock.systemUTC(), () -> ThreadLocalRandom.current().nextDouble());
    }

    ReconnectOnClose(@NonNull Duration delay, @NonNull Duration maxDelay, @NonNull Clock clock, @NonNull DoubleSupplier random) {
        this.delay = delay;
        this.maxDelay = maxDelay;
        this.clock = clock;
        this.random = random;
        this.nextDelay = delay;
    }

    @Override
    public void doOnClose(NostrClientService service, CloseStatus closeStatus) {
        scheduleReconnect(service, nextDelayAfterConnectionLoss());
    }

    private void scheduleReconnect(NostrClientService service, Duration backoff) {
        service.reconnect(jittered(backoff))
                .subscribe(success -> {
                    log.info("Reconnect attempt returned: {}", success);
                    if (success) {
                        onReconnected();
                    }
                }, e -> {
                    log.warn("Error while reconnecting to relay: {}", e.getMessage());
                    scheduleReconnect(service, advanceDelay());
                });
    }

    private synchronized Duration nextDelayAfterConnectionLoss() {
        boolean stable = reconnectedAt != null && !clock.instant().isBefore(reconnectedAt.plus(maxDelay));
        if (stable) {
            nextDelay = delay;
        }
        reconnectedAt = null;
        return advanceDelay();
    }

    private synchronized void onReconnected() {
        reconnectedAt = clock.instant();
    }

    /**
     * @return the current delay, doubling the delay of the next attempt (up to {@code maxDelay})
     */
    private synchronized Duration advanceDelay() {
        Duration current = nextDelay;
        Duration doubled = current.multipliedBy(2);
        nextDelay = doubled.compareTo(maxDelay) > 0 ? maxDelay : doubled;
        return current;
    }

    private Duration jittered(Duration backoff) {
        long half = backoff.toNanos() / 2;
        return Duration.ofNanos(half + (long) (random.getAsDouble() * (backoff.toNanos() - half)));
    }
}
