package org.tbk.nostr.relay.plugin.ratelimit;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.LongSupplier;

/**
 * Token buckets by key, least recently used first, holding at most {@code maxKeys}: a new key past that
 * evicts the least recently used one, which starts again with a full bucket.
 */
final class RateLimiter {
    static final int MAX_KEYS = 100_000;

    private static final long MINUTE_NANOS = 60_000_000_000L;

    private final RateLimit limit;
    private final long intervalNanos;
    private final LongSupplier nanoTime;
    private final RefusalLog refusalLog;
    private final ReentrantLock lock = new ReentrantLock();
    // guarded by lock
    private final LruMap buckets;

    RateLimiter(RateLimit limit, LongSupplier nanoTime) {
        this(limit, MAX_KEYS, nanoTime);
    }

    RateLimiter(RateLimit limit, int maxKeys, LongSupplier nanoTime) {
        this.limit = Objects.requireNonNull(limit, "limit");
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
        this.intervalNanos = MINUTE_NANOS / limit.perMinute();
        this.refusalLog = new RefusalLog(limit.name(), nanoTime);
        this.buckets = new LruMap(maxKeys);
    }

    boolean tryAcquire(String key) {
        boolean granted;
        lock.lock();
        try {
            // read inside the lock: a thread that read the clock earlier must not see time go backwards
            long now = nanoTime.getAsLong();
            Bucket bucket = buckets.get(key);
            if (bucket == null) {
                bucket = new Bucket(limit.burst(), now);
                buckets.put(key, bucket);
            }
            granted = bucket.tryTake(now);
        } finally {
            lock.unlock();
        }
        if (!granted) {
            refusalLog.refused();
        }
        return granted;
    }

    // visible for testing
    int size() {
        lock.lock();
        try {
            return buckets.size();
        } finally {
            lock.unlock();
        }
    }

    private static final class LruMap extends LinkedHashMap<String, Bucket> {
        private static final long serialVersionUID = 1L;
        private final int maxKeys;

        LruMap(int maxKeys) {
            super(16, 0.75f, true);
            this.maxKeys = maxKeys;
        }

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Bucket> eldest) {
            return size() > maxKeys;
        }
    }

    private final class Bucket {
        private long tokens;
        private long refilledAt;

        Bucket(long tokens, long now) {
            this.tokens = tokens;
            this.refilledAt = now;
        }

        boolean tryTake(long now) {
            // compare by difference: nanoTime may wrap
            long elapsed = now - refilledAt;
            if (elapsed > 0) {
                long intervals = elapsed / intervalNanos;
                tokens = Math.min(limit.burst(), tokens + intervals);
                refilledAt = tokens == limit.burst() ? now : refilledAt + intervals * intervalNanos;
            }
            if (tokens > 0) {
                tokens--;
                return true;
            }
            return false;
        }
    }
}
