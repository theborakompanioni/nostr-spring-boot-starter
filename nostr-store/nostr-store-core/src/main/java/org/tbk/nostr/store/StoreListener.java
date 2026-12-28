package org.tbk.nostr.store;

/**
 * Notified of stored events after their transaction has been committed.
 */
@FunctionalInterface
public interface StoreListener {

    /**
     * @param local {@code true} if this store instance stored the event, {@code false} if another process did
     */
    void onEvent(StoredEvent event, boolean local);
}
