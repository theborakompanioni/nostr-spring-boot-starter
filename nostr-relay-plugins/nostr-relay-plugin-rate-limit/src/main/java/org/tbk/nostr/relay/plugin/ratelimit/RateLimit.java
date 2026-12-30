package org.tbk.nostr.relay.plugin.ratelimit;

/**
 * A rate: {@code perMinute} tokens refill evenly, up to {@code burst}. Both are at least 1.
 */
public record RateLimit(String name, int perMinute, int burst) {

    public RateLimit {
        if (perMinute < 1) {
            throw new IllegalArgumentException(name + ": per-minute must be at least 1: " + perMinute);
        }
        if (burst < 1) {
            throw new IllegalArgumentException(name + ": burst must be at least 1: " + burst);
        }
    }
}
