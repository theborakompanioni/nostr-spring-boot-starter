package org.tbk.nostr.relay.config.nip40;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.tbk.nostr.nips.Nip40;
import org.tbk.nostr.relay.config.ClientOnlyEvents;
import org.tbk.nostr.relay.config.ConditionalOnRelayEnabled;
import org.tbk.nostr.relay.config.NostrRelayAutoConfiguration;
import org.tbk.nostr.relay.interceptor.InterceptorOrder;
import org.tbk.nostr.relay.nip40.Nip40Support;
import org.tbk.nostr.relay.nip40.interceptor.ExpiringEventHandlerInterceptor;
import org.tbk.nostr.relay.nip40.validation.ExpiredEventValidator;


@AutoConfiguration
@ConditionalOnRelayEnabled
@AutoConfigureBefore(NostrRelayAutoConfiguration.class)
@ConditionalOnClass(Nip40Support.class)
@ConditionalOnBean(Nip40Support.class)
public class Nip40AutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    @Order(30)
    ExpiredEventValidator nostrRelayExpiredEventValidator() {
        return new ExpiredEventValidator();
    }

    @Bean
    @ConditionalOnMissingBean
    @Order(InterceptorOrder.EXPIRATION)
    ExpiringEventHandlerInterceptor nostrRelayExpiringEventHandlerInterceptor(Nip40Support support) {
        return new ExpiringEventHandlerInterceptor(support);
    }

    @Bean
    ClientOnlyEvents nostrRelayExpiringClientOnlyEvents() {
        return new ClientOnlyEvents("expiring events", it -> Nip40.findExpiration(it).isPresent());
    }
}
