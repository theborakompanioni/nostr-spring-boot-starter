package org.tbk.nostr.relay.interceptor;

import org.tbk.nostr.relay.NostrRequestContext;

/**
 * Sends the client an authentication challenge (NIP-42).
 */
@FunctionalInterface
public interface AuthenticationChallenger {

    void challenge(NostrRequestContext context);
}
