package org.tbk.nostr.store.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Settings of the event store.
 *
 * @param enabled          whether the store is created
 * @param url              the jdbc url of a database of the store's own (sqlite or postgres); if not set, events are
 *                         stored in a database of the application
 * @param username         the user of the store's own database
 * @param password         the password of the store's own database
 * @param dataSource       the name of the application's {@code DataSource} bean to store events in, if there are several;
 *                         the primary one if not set
 * @param failFast         whether the application fails to start if the store cannot be opened; if not, only the store
 *                         is unavailable, and opened once its database can be reached
 * @param maxConnections   the most connections the store takes at a time on postgres, or for reading from sqlite without
 *                         WAL mode (default: half of the application's pool, 10 for a database of its own)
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
                                   String url,
                                   String username,
                                   String password,
                                   String dataSource,
                                   Boolean failFast,
                                   Integer maxConnections,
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
        failFast = failFast != null && failFast;
        if (maxConnections != null && maxConnections <= 0) {
            throw new IllegalArgumentException("'maxConnections' must be greater than zero");
        }
        initializeSchema = initializeSchema == null || initializeSchema;
        applyVanishRequests = applyVanishRequests == null || applyVanishRequests;
        verifyId = verifyId == null || verifyId;
        deletionRequestsExpire = deletionRequestsExpire == null || deletionRequestsExpire;
        strictTieOrder = strictTieOrder != null && strictTieOrder;
        sqlite = sqlite == null ? new Sqlite(null) : sqlite;
        postgres = postgres == null ? new Postgres(null, null) : postgres;
    }

    /**
     * Leaves out the url and the credentials.
     */
    @Override
    public String toString() {
        return "NostrStoreProperties[enabled=%s, dataSource=%s, failFast=%s]".formatted(enabled, dataSource, failFast);
    }
}
