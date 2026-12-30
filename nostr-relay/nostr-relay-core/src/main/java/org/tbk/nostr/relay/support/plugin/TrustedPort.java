package org.tbk.nostr.relay.support.plugin;

/**
 * The port for the tools of the operator.
 */
public final class TrustedPort {

    /**
     * The only address the trusted port listens on.
     */
    public static final String ADDRESS = "127.0.0.1";

    /**
     * The session attribute that is {@code true} if the client is trusted. It is set when the client connects.
     */
    public static final String SESSION_ATTRIBUTE = TrustedPort.class.getName() + ".trusted";

    private TrustedPort() {
        throw new UnsupportedOperationException();
    }
}
