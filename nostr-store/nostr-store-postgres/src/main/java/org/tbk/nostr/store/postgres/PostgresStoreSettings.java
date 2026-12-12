package org.tbk.nostr.store.postgres;

/**
 * Settings of a store on Postgres.
 *
 * @param liveDelivery        whether events are announced to, and received from, other processes on the database
 * @param catchUpWindow       how many seqs before the last seen one a listener reads again after a reconnect: must
 *                            cover the events of the longest ingest transaction
 * @param reconnectDelayMs    the pause before the listener reconnects
 * @param queryTimeoutSeconds the timeout of every statement, zero for none
 */
public record PostgresStoreSettings(boolean liveDelivery, int catchUpWindow, long reconnectDelayMs, int queryTimeoutSeconds) {

    public static PostgresStoreSettings defaults() {
        return new PostgresStoreSettings(true, 1_000, 1_000, 10);
    }

    public PostgresStoreSettings withLiveDelivery(boolean liveDelivery) {
        return new PostgresStoreSettings(liveDelivery, catchUpWindow, reconnectDelayMs, queryTimeoutSeconds);
    }

    public PostgresStoreSettings withReconnectDelayMs(long reconnectDelayMs) {
        return new PostgresStoreSettings(liveDelivery, catchUpWindow, reconnectDelayMs, queryTimeoutSeconds);
    }
}
