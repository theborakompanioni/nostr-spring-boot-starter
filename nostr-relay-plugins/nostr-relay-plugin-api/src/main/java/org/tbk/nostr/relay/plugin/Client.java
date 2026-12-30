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
     * Tells whether the client is on this machine and uses the trusted port of the relay, i.e. is a tool of its operator.
     * It says nothing about who it is: bans, signatures and logins apply as for all others. A web page opened in a browser
     * on this machine can use the port, too: do not grant more than e.g. an exemption from rate limits.
     */
    boolean isTrusted();

    /**
     * Returns all keys the client has logged in with (NIP-42).
     */
    Set<XonlyPublicKey> authenticatedKeys();
}
