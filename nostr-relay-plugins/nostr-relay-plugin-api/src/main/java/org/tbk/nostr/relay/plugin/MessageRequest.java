package org.tbk.nostr.relay.plugin;

/**
 * A message of a client. Implemented by the relay.
 */
@Experimental
public interface MessageRequest {

    MessageType type();

    Client client();
}
