package org.tbk.nostr.relay.config.nip70;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.tbk.nostr.relay.config.ConditionalOnRelayEnabled;
import org.tbk.nostr.relay.config.NostrRelayAutoConfiguration;
import org.tbk.nostr.relay.interceptor.InterceptorOrder;
import org.tbk.nostr.relay.nip70.interceptor.ProtectedEventInterceptor;

@AutoConfiguration
@ConditionalOnRelayEnabled
@AutoConfigureBefore(NostrRelayAutoConfiguration.class)
@ConditionalOnClass(ProtectedEventInterceptor.class)
public class Nip70AutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    @Order(InterceptorOrder.PROTECTED_EVENTS)
    ProtectedEventInterceptor nostrRelayProtectedEventInterceptor(@Value("${org.tbk.nostr.nip42.enabled:false}") boolean authenticationSupported) {
        return new ProtectedEventInterceptor(authenticationSupported);
    }
}
