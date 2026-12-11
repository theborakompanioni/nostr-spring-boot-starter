package org.tbk.nostr.client;

import lombok.NonNull;

import java.time.Duration;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;

import static com.google.common.base.Preconditions.checkArgument;

/**
 * Exponential backoff from {@code delay} up to {@code maxDelay}, with equal jitter: each delay is between half and all
 * of the backoff. Not thread-safe.
 */
final class Backoff {
    private final Duration delay;

    private final Duration maxDelay;

    // in [0, 1]: picks the delay between half and all of the backoff
    private final DoubleSupplier jitter;

    private Duration next;

    Backoff(Duration delay, Duration maxDelay) {
        this(delay, maxDelay, () -> ThreadLocalRandom.current().nextDouble());
    }

    Backoff(@NonNull Duration delay, @NonNull Duration maxDelay, @NonNull DoubleSupplier jitter) {
        Durations.checkPositive(delay, "delay");
        Durations.checkPositive(maxDelay, "maxDelay");
        checkArgument(delay.compareTo(maxDelay) <= 0, "delay must not be greater than maxDelay");
        this.delay = delay;
        this.maxDelay = maxDelay;
        this.jitter = jitter;
        this.next = delay;
    }

    /**
     * @return the next delay, doubling the backoff of the following one (up to {@code maxDelay})
     */
    Duration nextDelay() {
        Duration current = next;
        Duration doubled = current.multipliedBy(2);
        next = doubled.compareTo(maxDelay) > 0 ? maxDelay : doubled;

        long half = current.toNanos() / 2;
        return Duration.ofNanos(half + (long) (jitter.getAsDouble() * (current.toNanos() - half)));
    }

    /**
     * Starts again from {@code delay}.
     */
    void reset() {
        next = delay;
    }
}
