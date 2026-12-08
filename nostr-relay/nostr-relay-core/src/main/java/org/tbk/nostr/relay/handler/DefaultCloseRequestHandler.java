package org.tbk.nostr.relay.handler;

import org.tbk.nostr.proto.CloseRequest;
import org.tbk.nostr.relay.NostrRequestContext;

/**
 * Does not respond to {@code CLOSE} messages: NIP-01 only defines {@code CLOSED} messages for subscriptions refused
 * or ended by the relay. The subscription itself is removed by
 * {@link org.tbk.nostr.relay.interceptor.SubscriptionInterceptor}.
 */
public class DefaultCloseRequestHandler implements CloseRequestHandler {

    @Override
    public void handleCloseMessage(NostrRequestContext context, CloseRequest close) {
        // empty on purpose
    }
}
