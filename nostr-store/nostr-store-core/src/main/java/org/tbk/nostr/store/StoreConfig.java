package org.tbk.nostr.store;

import java.util.function.LongSupplier;

/**
 * Settings of an {@link EventStore}.
 *
 * @param maxLimit        the maximum number of events per filter (higher limits are clamped)
 * @param defaultLimit    the limit of filters without one
 * @param maxRanges       filters naming more index ranges (e.g. authors × kinds) are refused
 * @param deletionRequestsExpire whether an expired deletion request (kind 5) stops refusing its targets
 * @param strictTieOrder   whether a limit keeps the lowest ids of the oldest second it returns (one more query),
 *                         instead of the most recently stored events of that second
 * @param queryTimeoutMs  the deadline of a query in milliseconds, zero for none; on postgres rounded up to seconds,
 *                        for every statement
 * @param initializeSchema whether the schema is migrated when the store is opened
 * @param applyVanishRequests whether kind 62 events are applied as requests to vanish (NIP-62), whichever relay
 *                        they are addressed to; if not, they are stored like other events
 * @param verifyId        whether the id of an event is checked against its content
 * @param deleteChunkSize the number of events deleted per transaction by large deletes
 * @param vanishCheckIntervalMs how often unfinished requests to vanish are looked for
 * @param clock           the current time in unix seconds
 */
public record StoreConfig(int maxLimit,
                          int defaultLimit,
                          int maxRanges,
                          long queryTimeoutMs,
                          boolean initializeSchema,
                          boolean applyVanishRequests,
                          boolean verifyId,
                          boolean deletionRequestsExpire,
                          boolean strictTieOrder,
                          int deleteChunkSize,
                          long vanishCheckIntervalMs,
                          LongSupplier clock) {

    public StoreConfig {
        if (maxLimit <= 0 || defaultLimit <= 0 || defaultLimit > maxLimit) {
            throw new IllegalArgumentException("Limits must be positive and 'defaultLimit' at most 'maxLimit'");
        }
        if (maxRanges <= 0 || deleteChunkSize <= 0 || queryTimeoutMs < 0 || vanishCheckIntervalMs <= 0) {
            throw new IllegalArgumentException("Invalid store settings");
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    public static StoreConfig defaults() {
        return builder().build();
    }

    public Builder toBuilder() {
        return new Builder()
                .maxLimit(maxLimit).defaultLimit(defaultLimit).maxRanges(maxRanges).queryTimeoutMs(queryTimeoutMs)
                .initializeSchema(initializeSchema)
                .applyVanishRequests(applyVanishRequests).verifyId(verifyId)
                .deletionRequestsExpire(deletionRequestsExpire).strictTieOrder(strictTieOrder)
                .deleteChunkSize(deleteChunkSize).vanishCheckIntervalMs(vanishCheckIntervalMs).clock(clock);
    }

    public long now() {
        return clock.getAsLong();
    }

    public static final class Builder {
        private int maxLimit = 5_000;
        private Integer defaultLimit;
        // admits a feed of 2,000 authors × 3 kinds
        private int maxRanges = 6_000;
        private long queryTimeoutMs = 10_000;
        private boolean initializeSchema = true;
        private boolean applyVanishRequests = true;
        private boolean verifyId = true;
        private boolean deletionRequestsExpire = true;
        private boolean strictTieOrder;
        private int deleteChunkSize = 1_000;
        private long vanishCheckIntervalMs = 60_000;
        private LongSupplier clock = () -> System.currentTimeMillis() / 1_000;

        private Builder() {
        }

        public Builder maxLimit(int maxLimit) {
            this.maxLimit = maxLimit;
            return this;
        }

        public Builder defaultLimit(int defaultLimit) {
            this.defaultLimit = defaultLimit;
            return this;
        }

        public Builder maxRanges(int maxRanges) {
            this.maxRanges = maxRanges;
            return this;
        }

        public Builder queryTimeoutMs(long queryTimeoutMs) {
            this.queryTimeoutMs = queryTimeoutMs;
            return this;
        }

        public Builder initializeSchema(boolean initializeSchema) {
            this.initializeSchema = initializeSchema;
            return this;
        }

        public Builder applyVanishRequests(boolean applyVanishRequests) {
            this.applyVanishRequests = applyVanishRequests;
            return this;
        }

        public Builder verifyId(boolean verifyId) {
            this.verifyId = verifyId;
            return this;
        }

        public Builder deleteChunkSize(int deleteChunkSize) {
            this.deleteChunkSize = deleteChunkSize;
            return this;
        }

        public Builder vanishCheckIntervalMs(long vanishCheckIntervalMs) {
            this.vanishCheckIntervalMs = vanishCheckIntervalMs;
            return this;
        }

        public Builder clock(LongSupplier clock) {
            this.clock = clock;
            return this;
        }

        public Builder strictTieOrder(boolean strictTieOrder) {
            this.strictTieOrder = strictTieOrder;
            return this;
        }

        /**
         * Whether a deletion request (kind 5) with an expiration stops refusing its targets once it has expired,
         * and is purged like other events.
         */
        public Builder deletionRequestsExpire(boolean deletionRequestsExpire) {
            this.deletionRequestsExpire = deletionRequestsExpire;
            return this;
        }

        public StoreConfig build() {
            return new StoreConfig(maxLimit, defaultLimit != null ? defaultLimit : maxLimit, maxRanges, queryTimeoutMs,
                    initializeSchema, applyVanishRequests, verifyId, deletionRequestsExpire, strictTieOrder, deleteChunkSize,
                    vanishCheckIntervalMs, clock);
        }
    }
}
