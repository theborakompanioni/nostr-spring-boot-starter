package org.tbk.nostr.relay.plugin;

import java.util.Set;

/**
 * Handles events that ask the relay to do something, e.g. to join (NIP-43). They are neither stored nor passed on to
 * subscribers.
 *
 * <p>Called concurrently, after all policies accepted the event. There must only be one handler for a kind.
 */
@Experimental
public interface CommandHandler {

    /**
     * Returns the kinds of the events to handle: always the same ones.
     */
    Set<Integer> kinds();

    Reply handle(PublishRequest request);
}
