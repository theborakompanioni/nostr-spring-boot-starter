package org.tbk.nostr.relay.support.plugin;

import lombok.extern.slf4j.Slf4j;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.interceptor.AccessControlExemption;
import org.tbk.nostr.relay.interceptor.AuthenticationChallenger;
import org.tbk.nostr.relay.interceptor.RequestHandlerInterceptor;
import org.tbk.nostr.relay.plugin.Decision;
import org.tbk.nostr.relay.plugin.PublishPolicy;

import javax.annotation.Nullable;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * Refuses events that a policy refuses, unless the reason does not count for the event.
 */
@Slf4j
public class PublishPolicyInterceptor implements RequestHandlerInterceptor {

    private final List<PublishPolicy> policies;

    private final List<AccessControlExemption> exemptions;

    private final Set<Integer> commandKinds;

    private final PluginRefusals refusals;

    /**
     * @param challenger asks clients to log in, or {@code null} if they cannot
     */
    public PublishPolicyInterceptor(List<PublishPolicy> policies,
                                    List<AccessControlExemption> exemptions,
                                    Set<Integer> commandKinds,
                                    @Nullable AuthenticationChallenger challenger) {
        this.policies = List.copyOf(policies);
        this.exemptions = List.copyOf(exemptions);
        this.commandKinds = Set.copyOf(commandKinds);
        this.refusals = new PluginRefusals(challenger);
    }

    @Override
    public boolean preHandle(NostrRequestContext context, Request request) {
        if (request.getKindCase() != Request.KindCase.EVENT) {
            return true;
        }

        Event event = request.getEvent().getEvent();
        ContextPublishRequest publishRequest = ContextPublishRequest.of(context, event);
        for (PublishPolicy policy : policies) {
            Decision decision = PluginCalls.call(policy, () -> policy.check(publishRequest));
            if (decision.reason().filter(it -> counts(it, event)).isPresent()) {
                if (log.isDebugEnabled()) {
                    log.debug("{} refused event {}: {}", policy.getClass().getName(),
                            HexFormat.of().formatHex(event.getId().toByteArray()), decision.message());
                }
                return refusals.refuse(context, request, decision);
            }
        }
        return true;
    }

    // asks for exemptions only if needed: they might query the store
    private boolean counts(Decision.Reason reason, Event event) {
        return switch (reason) {
            case RATE_LIMITED -> true;
            case BLOCKED -> !isExempt(event);
            case NOT_ALLOWED, AUTH_REQUIRED -> !commandKinds.contains(event.getKind()) && !isExempt(event);
        };
    }

    private boolean isExempt(Event event) {
        return exemptions.stream().anyMatch(it -> it.isExempt(event));
    }
}
