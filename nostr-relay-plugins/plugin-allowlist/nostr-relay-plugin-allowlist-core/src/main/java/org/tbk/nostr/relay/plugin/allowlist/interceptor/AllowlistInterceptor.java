package org.tbk.nostr.relay.plugin.allowlist.interceptor;

import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.interceptor.AccessControlExemption;
import org.tbk.nostr.relay.interceptor.Refusals;
import org.tbk.nostr.relay.interceptor.RequestHandlerInterceptor;
import org.tbk.nostr.relay.plugin.allowlist.Allowlist;
import org.tbk.nostr.util.MorePublicKeys;

import java.util.List;

/**
 * Refuses events of authors not on the list, unless they are exempt. Reading and authenticating is open to all.
 */
public class AllowlistInterceptor implements RequestHandlerInterceptor {

    private final Allowlist allowlist;

    private final List<AccessControlExemption> exemptions;

    public AllowlistInterceptor(Allowlist allowlist, List<AccessControlExemption> exemptions) {
        this.allowlist = allowlist;
        this.exemptions = List.copyOf(exemptions);
    }

    @Override
    public boolean preHandle(NostrRequestContext context, Request request) {
        if (request.getKindCase() != Request.KindCase.EVENT) {
            return true;
        }
        Event event = request.getEvent().getEvent();
        if (allowlist.isAllowed(MorePublicKeys.fromEvent(event)) || exemptions.stream().anyMatch(it -> it.isExempt(event))) {
            return true;
        }
        return Refusals.refuse(context, request, "blocked: pubkey is not allowed.");
    }
}
