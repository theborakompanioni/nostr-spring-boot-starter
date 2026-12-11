package org.tbk.nostr.client;

import java.time.Duration;

import static com.google.common.base.Preconditions.checkArgument;

final class Durations {
    // schedulers and backoff compute in nanoseconds
    private static final Duration MAX = Duration.ofNanos(Long.MAX_VALUE);

    private Durations() {
        throw new UnsupportedOperationException();
    }

    /**
     * @throws IllegalArgumentException if the duration is not positive or longer than about 292 years
     */
    static Duration checkPositive(Duration duration, String name) {
        checkArgument(duration.isPositive(), "%s must be positive", name);
        checkArgument(duration.compareTo(MAX) <= 0, "%s must not be longer than %s", name, MAX);
        return duration;
    }
}
