package org.tbk.nostr.store.postgres;

/**
 * Settings of a store on Postgres.
 *
 * @param liveDelivery      whether events are announced to, and received from, other processes on the database.
 *                          Ephemeral events are not stored: they only reach the listeners of the process they
 *                          were given to
 * @param catchUpWindow     how many seqs before the last seen one a listener reads again after a reconnect: must
 *                          cover the events of the longest ingest transaction
 * @param reconnectDelayMs  the pause before the listener reconnects
 * @param listenerTimeoutMs how long the listener waits for an answer of the database before it reconnects, zero
 *                          for no limit
 */
public record PostgresStoreSettings(boolean liveDelivery, int catchUpWindow, long reconnectDelayMs, int listenerTimeoutMs) {

    public PostgresStoreSettings {
        if (catchUpWindow < 0 || reconnectDelayMs < 0 || listenerTimeoutMs < 0) {
            throw new IllegalArgumentException("Invalid store settings");
        }
    }

    public static PostgresStoreSettings defaults() {
        return new PostgresStoreSettings(true, 1_000, 1_000, 30_000);
    }

    public PostgresStoreSettings withLiveDelivery(boolean liveDelivery) {
        return new PostgresStoreSettings(liveDelivery, catchUpWindow, reconnectDelayMs, listenerTimeoutMs);
    }

    public PostgresStoreSettings withCatchUpWindow(int catchUpWindow) {
        return new PostgresStoreSettings(liveDelivery, catchUpWindow, reconnectDelayMs, listenerTimeoutMs);
    }

    public PostgresStoreSettings withReconnectDelayMs(long reconnectDelayMs) {
        return new PostgresStoreSettings(liveDelivery, catchUpWindow, reconnectDelayMs, listenerTimeoutMs);
    }

    public PostgresStoreSettings withListenerTimeoutMs(int listenerTimeoutMs) {
        return new PostgresStoreSettings(liveDelivery, catchUpWindow, reconnectDelayMs, listenerTimeoutMs);
    }
}
