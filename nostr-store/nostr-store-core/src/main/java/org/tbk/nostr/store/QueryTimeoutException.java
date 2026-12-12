package org.tbk.nostr.store;

/**
 * A query that exceeded its deadline.
 */
public class QueryTimeoutException extends StoreException {
    public QueryTimeoutException(String message) {
        super(message);
    }
}
