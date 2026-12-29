package org.tbk.nostr.relay.plugin;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.tbk.nostr.proto.Event;

/**
 * An event a client wants to publish. Implemented by the relay.
 */
@Experimental
public interface PublishRequest {

    /**
     * Returns the event: its id and signature are valid.
     */
    Event event();

    /**
     * Returns who wrote the event. This is not necessarily who sends it: see {@link #client()}.
     */
    XonlyPublicKey author();

    Client client();
}
