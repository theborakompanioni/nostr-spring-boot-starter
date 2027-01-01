package org.tbk.nostr.relay.config.nip1;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.relay.config.ClientOnlyEvents;
import org.tbk.nostr.relay.config.ConditionalOnRelayEnabled;
import org.tbk.nostr.relay.config.NostrRelayAutoConfiguration;
import org.tbk.nostr.relay.interceptor.InterceptorOrder;
import org.tbk.nostr.relay.nip1.Nip1Support;
import org.tbk.nostr.relay.nip1.interceptor.ReplaceableEventInterceptor;
import org.tbk.nostr.relay.nip1.validation.AddressableEventValidator;

@Slf4j
@ConditionalOnClass(Nip1Support.class)
@AutoConfiguration
@ConditionalOnRelayEnabled
@AutoConfigureBefore(NostrRelayAutoConfiguration.class)
public class Nip1AutoConfiguration {

    // validators
    @Bean
    @ConditionalOnMissingBean
    @Order(20)
    AddressableEventValidator nostrRelayAddressableEventValidator() {
        return new AddressableEventValidator();
    }
    // validators - end

    @Bean
    @ConditionalOnMissingBean
    @Order(InterceptorOrder.REPLACEABLE)
    @ConditionalOnBean(Nip1Support.class)
    ReplaceableEventInterceptor nostrRelayReplaceableEventRequestHandlerInterceptor(Nip1Support support) {
        return new ReplaceableEventInterceptor(support);
    }

    @Bean
    @ConditionalOnBean(Nip1Support.class)
    ClientOnlyEvents nostrRelayReplaceableClientOnlyEvents() {
        return new ClientOnlyEvents("replaceable events", it -> Nip1.isReplaceableEvent(it) || Nip1.isAddressableEvent(it));
    }

}
