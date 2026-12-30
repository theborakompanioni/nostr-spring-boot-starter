package org.tbk.nostr.relay.plugin.ratelimit;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import lombok.extern.slf4j.Slf4j;

import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Logs the refusals of one limit, at most once a minute.
 */
@Slf4j
final class RefusalLog {
    private static final long INTERVAL_NANOS = Duration.ofMinutes(1).toNanos();

    private final String limitName;
    private final LongSupplier nanoTime;
    private final AtomicLong count = new AtomicLong();
    // when the next line may be logged
    private final AtomicLong nextLog;

    RefusalLog(String limitName, LongSupplier nanoTime) {
        this.limitName = Objects.requireNonNull(limitName, "limitName");
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
        this.nextLog = new AtomicLong(nanoTime.getAsLong());
    }

    @SuppressFBWarnings(value = "CRLF_INJECTION_LOGS", justification = "logs the name of a configured limit and a count")
    void refused() {
        count.incrementAndGet();
        long now = nanoTime.getAsLong();
        long next = nextLog.get();
        if (now - next >= 0 && nextLog.compareAndSet(next, now + INTERVAL_NANOS)) {
            log.info("Rate limit {} refused {} message(s) (logged at most once a minute)", limitName, count.getAndSet(0));
        }
    }
}
