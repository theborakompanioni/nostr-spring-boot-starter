package org.tbk.nostr.relay.plugin.ratelimit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

class RateLimiterTest {

    private static final long SECOND = Duration.ofSeconds(1).toNanos();

    private final AtomicLong now = new AtomicLong(1_000);

    private RateLimiter limiter;

    @BeforeEach
    void setUp() {
        // one token every 10 seconds, burst of 3
        limiter = new RateLimiter(new RateLimit("events-per-ip", 6, 3), now::get);
    }

    private static int drain(RateLimiter limiter, String key) {
        int granted = 0;
        while (limiter.tryAcquire(key)) {
            granted++;
        }
        return granted;
    }

    @Test
    void itShouldGrantTheBurstThenRefuse() {
        assertThat(drain(limiter, "a"), is(3));
    }

    @Test
    void itShouldRefillEvenly() {
        drain(limiter, "a");

        now.addAndGet(10 * SECOND - 1);
        assertThat(limiter.tryAcquire("a"), is(false));

        now.addAndGet(1);
        assertThat(limiter.tryAcquire("a"), is(true));
        assertThat(limiter.tryAcquire("a"), is(false));
    }

    @Test
    void itShouldNotDelayTheRefillByRefusals() {
        drain(limiter, "a");

        now.addAndGet(5 * SECOND / 2);
        assertThat(limiter.tryAcquire("a"), is(false));
        now.addAndGet(5 * SECOND / 2);
        assertThat(limiter.tryAcquire("a"), is(false));
        now.addAndGet(5 * SECOND / 2);
        assertThat(limiter.tryAcquire("a"), is(false));
        now.addAndGet(5 * SECOND / 2);
        assertThat(limiter.tryAcquire("a"), is(true));
    }

    @Test
    void itShouldNotRefillAboveTheBurst() {
        drain(limiter, "a");

        now.addAndGet(3600 * SECOND);

        assertThat(drain(limiter, "a"), is(3));
    }

    @Test
    void itShouldNotLoseTokensIfTheClockIsBehind() {
        drain(limiter, "a");
        now.addAndGet(10 * SECOND);
        assertThat(limiter.tryAcquire("a"), is(true));

        now.addAndGet(-5 * SECOND);
        assertThat(limiter.tryAcquire("a"), is(false));

        now.addAndGet(15 * SECOND);
        assertThat(limiter.tryAcquire("a"), is(true));
        assertThat(limiter.tryAcquire("a"), is(false));
    }

    @Test
    void itShouldRefillAcrossTheClockWrapping() {
        now.set(Long.MAX_VALUE - 5 * SECOND);
        drain(limiter, "a");

        now.addAndGet(10 * SECOND);

        assertThat(now.get() < 0, is(true));
        assertThat(limiter.tryAcquire("a"), is(true));
        assertThat(limiter.tryAcquire("a"), is(false));
    }

    @Test
    void itShouldCountKeysSeparately() {
        drain(limiter, "a");

        assertThat(drain(limiter, "b"), is(3));
    }

    @Test
    void itShouldDropTheLeastRecentlyUsedKey() {
        RateLimiter small = new RateLimiter(new RateLimit("events-per-ip", 6, 1), 3, now::get);

        assertThat(small.tryAcquire("a"), is(true));
        assertThat(small.tryAcquire("b"), is(true));
        assertThat(small.tryAcquire("c"), is(true));
        assertThat(small.tryAcquire("a"), is(false));
        assertThat(small.tryAcquire("d"), is(true));
        assertThat(small.size(), is(3));

        assertThat(small.tryAcquire("a"), is(false));
        assertThat(small.tryAcquire("c"), is(false));
        assertThat(small.tryAcquire("d"), is(false));
        assertThat(small.tryAcquire("b"), is(true));
    }

    @Test
    void itShouldNeverGrantMoreThanTheBurst() throws InterruptedException {
        RateLimiter shared = new RateLimiter(new RateLimit("events-per-ip", 60, 50), now::get);
        AtomicInteger granted = new AtomicInteger();
        CountDownLatch start = new CountDownLatch(1);

        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            threads.add(Thread.ofPlatform().start(() -> {
                try {
                    start.await();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }
                for (int j = 0; j < 100; j++) {
                    if (shared.tryAcquire("a")) {
                        granted.incrementAndGet();
                    }
                }
            }));
        }
        start.countDown();
        for (Thread thread : threads) {
            thread.join();
        }

        assertThat(granted.get(), is(50));
    }

    @Test
    void itShouldRefuseInvalidLimits() {
        assertThrows(IllegalArgumentException.class, () -> new RateLimit("x", 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new RateLimit("x", -1, 1));
        assertThrows(IllegalArgumentException.class, () -> new RateLimit("x", 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new RateLimit("x", 1, -1));
    }
}
