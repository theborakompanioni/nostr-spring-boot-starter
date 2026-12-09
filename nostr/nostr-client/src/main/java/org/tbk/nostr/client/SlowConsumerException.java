package org.tbk.nostr.client;

import java.io.Serial;

/**
 * Signals that a consumer did not keep up with the responses of the relay: more responses arrived than its buffer
 * can hold. The consumer is terminated with this exception; if it consumed a subscription, the subscription is closed.
 */
public final class SlowConsumerException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = 1L;

    public SlowConsumerException(String message) {
        super(message);
    }
}
