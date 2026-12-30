package org.tbk.nostr.relay.support.plugin;

/**
 * The address of a client.
 */
public final class ClientAddress {

    /**
     * The session attribute with the {@link java.net.InetSocketAddress} of the client, as in the request it connected
     * with. The address of the session may lack forwarded headers, e.g. with Jetty.
     */
    public static final String SESSION_ATTRIBUTE = ClientAddress.class.getName() + ".address";

    private ClientAddress() {
        throw new UnsupportedOperationException();
    }
}
