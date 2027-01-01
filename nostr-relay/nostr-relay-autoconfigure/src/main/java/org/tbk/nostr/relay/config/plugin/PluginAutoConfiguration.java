package org.tbk.nostr.relay.config.plugin;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.tbk.nostr.relay.config.ConditionalOnRelayEnabled;
import org.tbk.nostr.relay.config.NostrRelayAutoConfiguration;
import org.tbk.nostr.relay.config.store.NostrRelayStoreAutoConfiguration;
import org.tbk.nostr.relay.NostrSupport;
import org.tbk.nostr.relay.interceptor.AccessControlExemption;
import org.tbk.nostr.relay.interceptor.AuthenticationChallenger;
import org.tbk.nostr.relay.interceptor.InterceptorOrder;
import org.tbk.nostr.relay.plugin.CommandHandler;
import org.tbk.nostr.relay.plugin.EventReader;
import org.tbk.nostr.relay.plugin.MessagePolicy;
import org.tbk.nostr.relay.plugin.PublishPolicy;
import org.tbk.nostr.relay.support.plugin.CommandInterceptor;
import org.tbk.nostr.relay.support.plugin.MessagePolicies;
import org.tbk.nostr.relay.support.plugin.PublishPolicyInterceptor;

import java.util.List;

/**
 * Runs the plugins of the relay: beans of the types in {@code org.tbk.nostr.relay.plugin}.
 */
@AutoConfiguration(after = NostrRelayStoreAutoConfiguration.class, before = NostrRelayAutoConfiguration.class)
@ConditionalOnRelayEnabled
@ConditionalOnClass(PublishPolicyInterceptor.class)
class PluginAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    @Order(InterceptorOrder.MESSAGE_POLICIES)
    MessagePolicies nostrRelayMessagePolicies(ObjectProvider<MessagePolicy> policies,
                                    ObjectProvider<AuthenticationChallenger> challenger) {
        return new MessagePolicies(policies.orderedStream().toList(), challenger.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    @Order(InterceptorOrder.ACCESS_CONTROL)
    PublishPolicyInterceptor nostrRelayPublishPolicyInterceptor(ObjectProvider<PublishPolicy> policies,
                                                      ObjectProvider<AccessControlExemption> exemptions,
                                                      CommandInterceptor commandInterceptor,
                                                      ObjectProvider<AuthenticationChallenger> challenger) {
        return new PublishPolicyInterceptor(policies.orderedStream().toList(), exemptions.orderedStream().toList(),
                commandInterceptor.kinds(), challenger.getIfAvailable());
    }

    @Bean
    @ConditionalOnMissingBean
    @Order(InterceptorOrder.COMMANDS)
    CommandInterceptor nostrRelayCommandInterceptor(ObjectProvider<CommandHandler> handlers) {
        return new CommandInterceptor(handlers.orderedStream().toList());
    }

    @Bean
    @ConditionalOnBean(NostrSupport.class)
    @ConditionalOnMissingBean
    EventReader nostrRelayEventReader(NostrSupport support) {
        return filter -> support.findAll(List.of(filter)).collectList().block();
    }
}
