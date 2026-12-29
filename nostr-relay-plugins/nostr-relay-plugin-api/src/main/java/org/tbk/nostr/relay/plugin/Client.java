package org.tbk.nostr.relay.plugin;

import fr.acinq.bitcoin.XonlyPublicKey;

import java.net.InetAddress;
import java.util.Optional;
import java.util.Set;

/**
 * Who sends a message. Implemented by the relay.
 */
@Experimental
public interface Client {

    /**
     * Returns the address of the client, if known. Behind a proxy, it is the one of the proxy unless the application is
     * configured to use forwarded headers.
     */
    Optional<InetAddress> address();

    /**
     * Returns all keys the client has logged in with (NIP-42).
     */
    Set<XonlyPublicKey> authenticatedKeys();
}
