package org.tbk.nostr.relay;

import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;

/**
 * Publishes events of the application: they are stored and passed on to the subscribers of the relay, as if a client
 * had sent them.
 *
 * <p>Within a transaction on the database of the store, both happen once it commits.
 */
public interface NostrRelayPublisher {

    /**
     * Publishes the event. It must be valid, as events of clients, but policies for clients (e.g. who may publish) do
     * not apply.
     *
     * @param event a signed event
     * @return whether the event has been accepted, and why not
     * @throws RuntimeException if the events cannot be stored at all, e.g. if the database is not available
     */
    OkResponse publish(Event event);
}
