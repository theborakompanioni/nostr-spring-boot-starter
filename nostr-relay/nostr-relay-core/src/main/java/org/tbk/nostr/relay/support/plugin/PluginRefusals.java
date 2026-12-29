package org.tbk.nostr.relay.support.plugin;

import lombok.RequiredArgsConstructor;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.interceptor.AuthenticationChallenger;
import org.tbk.nostr.relay.interceptor.Refusals;
import org.tbk.nostr.relay.plugin.Decision;

import javax.annotation.Nullable;

/**
 * Answers what a plugin refused.
 */
@RequiredArgsConstructor
class PluginRefusals {

    private static final String AUTH_REQUIRED = "auth-required:";

    // null without NIP-42
    @Nullable
    private final AuthenticationChallenger challenger;

    /**
     * @return always {@code false}
     */
    boolean refuse(NostrRequestContext context, Request request, Decision decision) {
        return Refusals.refuse(context, request, message(context, decision));
    }

    /**
     * Returns the message of a refusal. If the client has to log in, it is sent a challenge first: it can log in right
     * away when it receives the refusal.
     */
    String message(NostrRequestContext context, Decision decision) {
        if (decision.reason().filter(Decision.Reason.AUTH_REQUIRED::equals).isEmpty()) {
            return decision.message();
        }
        if (challenger == null) {
            return withPrefix("blocked:", decision);
        }
        if (context.isAuthenticated()) {
            return withPrefix("restricted:", decision);
        }
        challenger.challenge(context);
        return decision.message();
    }

    private static String withPrefix(String prefix, Decision decision) {
        return prefix + decision.message().substring(AUTH_REQUIRED.length());
    }
}
