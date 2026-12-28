package org.tbk.nostr.store.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Settings of the event store.
 *
 * @param enabled          whether the store is created
 * @param initializeSchema whether the store migrates its schema on start (own flyway history
 *                         {@code nostr_store_schema_history}); if not, the schema is left alone
 * @param applyVanishRequests whether requests to vanish (kind 62) are applied, whichever relay they are addressed
 *                         to; if not, they are stored like other events
 * @param verifyId         whether the id of an event is checked before it is stored
 * @param deletionRequestsExpire whether an expired deletion request (kind 5) stops refusing its targets
 * @param strictTieOrder   whether a limit keeps the lowest ids of the oldest second it returns
 * @param maxLimit         the most events a filter returns
 * @param defaultLimit     the events a filter without limit returns ({@code maxLimit} if not set)
 * @param maxRanges        the most index ranges a filter may name (e.g. authors × kinds): broader filters are refused
 * @param queryTimeout     the time a query may take; on postgres rounded up to seconds, for every statement
 * @param deleteChunkSize  the number of events deleted per transaction by large deletes, e.g. a request to vanish
 *                         of an author with many events (default 1,000). Other writes wait for a chunk on sqlite:
 *                         smaller chunks shorten that wait and make the delete take longer overall
 * @param sqlite           settings on sqlite
 * @param postgres         settings on postgres
 */
@ConfigurationProperties(prefix = "org.tbk.nostr.store")
public record NostrStoreProperties(Boolean enabled,
                                   Boolean initializeSchema,
                                   Boolean applyVanishRequests,
                                   Boolean verifyId,
                                   Boolean deletionRequestsExpire,
                                   Boolean strictTieOrder,
                                   Integer maxLimit,
                                   Integer defaultLimit,
                                   Integer maxRanges,
                                   Duration queryTimeout,
                                   Integer deleteChunkSize,
                                   Sqlite sqlite,
                                   Postgres postgres) {

    /**
     * @param readerPoolSize the number of read-only connections (file databases only)
     */
    public record Sqlite(Integer readerPoolSize) {
    }

    /**
     * @param liveDelivery  whether events are announced to, and received from, other processes on the database
     *                      (not ephemeral events: they are not stored)
     * @param catchUpWindow how many events before the last seen one a listener reads again after a reconnect
     */
    public record Postgres(Boolean liveDelivery, Integer catchUpWindow) {
    }

    public NostrStoreProperties {
        enabled = enabled == null || enabled;
        initializeSchema = initializeSchema == null || initializeSchema;
        applyVanishRequests = applyVanishRequests == null || applyVanishRequests;
        verifyId = verifyId == null || verifyId;
        deletionRequestsExpire = deletionRequestsExpire == null || deletionRequestsExpire;
        strictTieOrder = strictTieOrder != null && strictTieOrder;
        sqlite = sqlite == null ? new Sqlite(null) : sqlite;
        postgres = postgres == null ? new Postgres(null, null) : postgres;
    }
}
