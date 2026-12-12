package org.tbk.nostr.store;

/**
 * A filter the store refuses, e.g. one with more ranges than allowed.
 */
public class UnsupportedFilterException extends RuntimeException {
    public UnsupportedFilterException(String message) {
        super(message);
    }
}
