package org.tbk.nostr.store.codec;

/**
 * An event that cannot be stored, e.g. with a negative {@code created_at}.
 */
public class InvalidEventException extends RuntimeException {
    public InvalidEventException(String message) {
        super(message);
    }
}
