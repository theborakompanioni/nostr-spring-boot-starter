package org.tbk.nostr.relay.nip62.interceptor;

import org.tbk.nostr.base.Kinds;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.interceptor.RequestHandlerInterceptor;

/**
 * Requests to vanish (NIP-62, kind 62) are applied, not served: they are not passed on to subscribers.
 */
public class VanishRequestInterceptor implements RequestHandlerInterceptor {

    @Override
    public void postHandle(NostrRequestContext context, Request request) {
        context.getHandledEvent()
                .filter(it -> it.getKind() == Kinds.kindRequestToVanish.getValue())
                .ifPresent(it -> context.clearHandledEvent());
    }
}
