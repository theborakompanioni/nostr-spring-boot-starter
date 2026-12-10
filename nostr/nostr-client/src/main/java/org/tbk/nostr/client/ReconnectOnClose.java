package org.tbk.nostr.client;

import lombok.NonNull;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.socket.CloseStatus;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;

import static com.google.common.base.Preconditions.checkArgument;


/**
 * Reconnects with exponential backoff (from {@code delay} up to {@code maxDelay}, with jitter). The delay resets once a
 * connection has been stable for {@code maxDelay}. After {@code maxAttempts} failed attempts (unlimited by default) it
 * gives up, see {@link NostrClientService#giveUp(Throwable)}. Use one instance per client.
 */
@Slf4j
public class ReconnectOnClose implements OnCloseHandler {

    private static final Duration defaultMaxDelay = Duration.ofMinutes(2);

    private final Duration maxDelay;

    private final int maxAttempts;

    private final Clock clock;

    // guarded by this
    private final Backoff backoff;

    // guarded by this: when the last reconnect succeeded, null if the connection has been lost since
    private Instant reconnectedAt;

    // guarded by this: the number of lost connections
    private long losses;

    public ReconnectOnClose() {
        this(Duration.ofSeconds(5));
    }

    /**
     * Backs off up to 2 minutes, or {@code delay} if greater.
     */
    public ReconnectOnClose(Duration delay) {
        this(delay, delay.compareTo(defaultMaxDelay) > 0 ? delay : defaultMaxDelay);
    }

    public ReconnectOnClose(Duration delay, Duration maxDelay) {
        this(delay, maxDelay, Clock.systemUTC(), () -> ThreadLocalRandom.current().nextDouble());
    }

    /**
     * Gives up after {@code maxAttempts} failed attempts per lost connection.
     */
    public ReconnectOnClose(Duration delay, Duration maxDelay, int maxAttempts) {
        this(delay, maxDelay, maxAttempts, Clock.systemUTC(), () -> ThreadLocalRandom.current().nextDouble());
    }

    ReconnectOnClose(@NonNull Duration delay, @NonNull Duration maxDelay, @NonNull Clock clock, @NonNull DoubleSupplier jitter) {
        this(delay, maxDelay, Integer.MAX_VALUE, clock, jitter);
    }

    ReconnectOnClose(@NonNull Duration delay, @NonNull Duration maxDelay, int maxAttempts, @NonNull Clock clock, @NonNull DoubleSupplier jitter) {
        checkArgument(maxAttempts > 0, "maxAttempts must be positive");
        this.backoff = new Backoff(delay, maxDelay, jitter);
        this.maxDelay = maxDelay;
        this.maxAttempts = maxAttempts;
        this.clock = clock;
    }

    @Override
    public void doOnClose(NostrClientService service, CloseStatus closeStatus) {
        long loss;
        Duration delay;
        synchronized (this) {
            loss = ++losses;
            delay = nextDelayAfterConnectionLoss();
        }
        scheduleReconnect(service, loss, delay, 1);
    }

    private void scheduleReconnect(NostrClientService service, long loss, Duration delay, int attempt) {
        service.reconnect(delay)
                .subscribe(success -> {
                    log.info("Reconnect attempt returned: {}", success);
                    if (success) {
                        onReconnected(loss);
                    }
                }, e -> {
                    log.warn("Error while reconnecting to relay (attempt {} of {}): {}", attempt,
                            maxAttempts == Integer.MAX_VALUE ? "unlimited" : maxAttempts, e.getMessage());
                    if (attempt >= maxAttempts) {
                        service.giveUp(e);
                    } else {
                        scheduleReconnect(service, loss, nextDelay(), attempt + 1);
                    }
                });
    }

    private synchronized Duration nextDelayAfterConnectionLoss() {
        boolean stable = reconnectedAt != null && !clock.instant().isBefore(reconnectedAt.plus(maxDelay));
        if (stable) {
            backoff.reset();
        }
        reconnectedAt = null;
        return backoff.nextDelay();
    }

    private synchronized void onReconnected(long loss) {
        // the success of a connection that has been lost again in the meantime is stale
        if (loss == losses) {
            reconnectedAt = clock.instant();
        }
    }

    private synchronized Duration nextDelay() {
        return backoff.nextDelay();
    }
}
