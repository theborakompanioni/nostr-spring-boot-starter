package org.tbk.nostr.relay.config.plugin;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.tbk.nostr.relay.interceptor.AccessControlExemption;
import org.tbk.nostr.relay.interceptor.AuthenticationChallenger;
import org.tbk.nostr.relay.interceptor.InterceptorOrder;
import org.tbk.nostr.relay.plugin.MessagePolicy;
import org.tbk.nostr.relay.plugin.PublishPolicy;
import org.tbk.nostr.relay.support.plugin.MessagePolicies;
import org.tbk.nostr.relay.support.plugin.PublishPolicyInterceptor;

import java.util.Set;

/**
 * Runs the plugins of the relay: beans of the types in {@code org.tbk.nostr.relay.plugin}.
 */
@AutoConfiguration
@ConditionalOnClass(PublishPolicyInterceptor.class)
class PluginAutoConfiguration {

    @Bean
    @Order(InterceptorOrder.MESSAGE_POLICIES)
    MessagePolicies messagePolicies(ObjectProvider<MessagePolicy> policies,
                                    ObjectProvider<AuthenticationChallenger> challenger) {
        return new MessagePolicies(policies.orderedStream().toList(), challenger.getIfAvailable());
    }

    @Bean
    @Order(InterceptorOrder.ACCESS_CONTROL)
    PublishPolicyInterceptor publishPolicyInterceptor(ObjectProvider<PublishPolicy> policies,
                                                      ObjectProvider<AccessControlExemption> exemptions,
                                                      ObjectProvider<AuthenticationChallenger> challenger) {
        return new PublishPolicyInterceptor(policies.orderedStream().toList(), exemptions.orderedStream().toList(),
                Set.of(), challenger.getIfAvailable());
    }
}
