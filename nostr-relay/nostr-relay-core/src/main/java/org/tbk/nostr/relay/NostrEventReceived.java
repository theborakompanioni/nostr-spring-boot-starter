package org.tbk.nostr.relay;

import org.tbk.nostr.proto.Event;

import static java.util.Objects.requireNonNull;

/**
 * Tells the application (as Spring application event) about an event a client sent, after the relay accepted it and
 * passed it on. Not about duplicates, requests to vanish, or events the application published itself.
 *
 * <p>The client gets its answer after all listeners have been called: slow ones should be asynchronous.
 */
public record NostrEventReceived(Event event) {

    public NostrEventReceived {
        requireNonNull(event);
    }
}
