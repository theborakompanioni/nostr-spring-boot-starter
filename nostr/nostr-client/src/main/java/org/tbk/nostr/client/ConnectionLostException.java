package org.tbk.nostr.client;

import java.io.Serial;

/**
 * Signals that the connection to the relay has been lost before the relay answered a request that cannot be sent
 * again on a new connection, e.g. an {@code AUTH} (its challenge belongs to the lost connection).
 */
public final class ConnectionLostException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public ConnectionLostException(String message) {
        super(message);
    }
}
