package org.tbk.nostr.store.testing;

import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.StoreConfig;

/**
 * What an engine provides to run the shared store tests.
 */
public interface StoreTestSupport {

    /**
     * Opens a store on a new, empty database.
     */
    EventStore open(StoreConfig config);

    /**
     * Counts the rows of a table of the store opened last.
     */
    long countRows(String table);
}
