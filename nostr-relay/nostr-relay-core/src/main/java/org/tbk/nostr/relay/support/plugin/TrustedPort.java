package org.tbk.nostr.relay.support.plugin;

/**
 * The port for the tools of the operator.
 */
public final class TrustedPort {

    /**
     * The only address the trusted port listens on.
     */
    public static final String ADDRESS = "127.0.0.1";

    private TrustedPort() {
        throw new UnsupportedOperationException();
    }
}
