package org.tbk.nostr.client;

import java.io.Serial;

/**
 * Signals that the client has stopped before a request has been answered. If the client gave up, e.g. as reconnecting
 * failed, the cause is the reason.
 */
public final class ClientStoppedException extends IllegalStateException {

    @Serial
    private static final long serialVersionUID = 1L;

    public ClientStoppedException(String message, Throwable cause) {
        super(message, cause);
    }
}
