package org.tbk.nostr.example.relay;

import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.tbk.nostr.example.relay.impl.StoreEventStreamSupport;
import org.tbk.nostr.relay.interceptor.InterceptorOrder;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.example.relay.impl.ExampleConnectionEstablishedHandler;
import org.tbk.nostr.example.relay.impl.NostrSupportService;
import org.tbk.nostr.identity.MoreIdentities;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.relay.handler.ConnectionEstablishedHandler;
import org.tbk.nostr.relay.interceptor.SearchUnsupportedInterceptor;

@Slf4j
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(NostrRelayExampleApplicationProperties.class)
@RequiredArgsConstructor
class NostrRelayExampleApplicationConfig {

    @NonNull
    private final NostrRelayExampleApplicationProperties properties;

    @Bean
    @ConditionalOnProperty("org.tbk.nostr.example.relay.identity.mnemonics")
    Signer serverSigner() {
        return properties.getIdentity()
                .map(NostrRelayExampleApplicationProperties.IdentityProperties::getSeed)
                .map(MoreIdentities::fromSeed)
                .map(SimpleSigner::fromIdentity)
                .orElseThrow();
    }

    @Bean
    NostrSupportService nipSupportService(EventStore eventStore) {
        return new NostrSupportService(eventStore);
    }

    // passes events on to subscribers after the interceptors that might still drop them, see the relay's default
    @Bean
    @Order(InterceptorOrder.EVENT_STREAM)
    StoreEventStreamSupport storeEventStreamSupport(EventStore eventStore) {
        return new StoreEventStreamSupport(eventStore);
    }

    @Bean
    ConnectionEstablishedHandler exampleConnectionEstablishedHandler() {
        return new ExampleConnectionEstablishedHandler(this.properties);
    }

    // after the max filter count, well before the subscriptions are added (last)
    @Bean
    @Order(InterceptorOrder.MAX_FILTER_COUNT + 5)
    SearchUnsupportedInterceptor searchUnsupportedInterceptor() {
        return new SearchUnsupportedInterceptor();
    }
}
