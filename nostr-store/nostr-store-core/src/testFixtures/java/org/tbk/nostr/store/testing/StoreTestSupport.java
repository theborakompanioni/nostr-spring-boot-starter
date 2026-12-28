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
     * Opens another store on the database of the store opened last.
     */
    EventStore reopen(StoreConfig config);

    /**
     * Counts the rows of a table of the store opened last.
     *
     * @param table a table, optionally followed by a {@code WHERE} clause
     */
    long countRows(String table);

    /**
     * Runs a statement on the database of the store opened last, behind the back of the store.
     */
    void execute(String sql);

    /**
     * Makes the database of the store opened last refuse the index entries of a kind: an event of that kind with
     * an indexed tag fails after its row has been written.
     */
    void refuseTagsOfKind(int kind);
}
