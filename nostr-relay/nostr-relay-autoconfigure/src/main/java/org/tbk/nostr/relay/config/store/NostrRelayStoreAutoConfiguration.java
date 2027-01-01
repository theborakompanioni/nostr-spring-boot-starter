package org.tbk.nostr.relay.config.store;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.core.annotation.Order;
import org.tbk.nostr.relay.EventStreamSupport;
import org.tbk.nostr.relay.NostrRelayPublisher;
import org.tbk.nostr.relay.NostrSupport;
import org.tbk.nostr.relay.config.ConditionalOnRelayEnabled;
import org.tbk.nostr.relay.config.NostrRelayAutoConfiguration;
import org.tbk.nostr.relay.config.nip1.Nip1AutoConfiguration;
import org.tbk.nostr.relay.config.nip40.Nip40AutoConfiguration;
import org.tbk.nostr.relay.config.nip9.Nip9AutoConfiguration;
import org.tbk.nostr.relay.interceptor.InterceptorOrder;
import org.tbk.nostr.relay.interceptor.SearchUnsupportedInterceptor;
import org.tbk.nostr.relay.interceptor.ValidatingEventInterceptor;
import org.tbk.nostr.relay.store.StoreEventStreamSupport;
import org.tbk.nostr.relay.store.StoreNostrSupport;
import org.tbk.nostr.relay.support.EventToSubscribers;
import org.tbk.nostr.relay.support.SimpleNostrRelayPublisher;
import org.tbk.nostr.store.EventStore;

/**
 * Keeps the events of the relay in the event store, unless the application has its own {@link NostrSupport}.
 */
@AutoConfiguration(
        afterName = "org.tbk.nostr.store.config.NostrStoreAutoConfiguration",
        before = {NostrRelayAutoConfiguration.class, Nip1AutoConfiguration.class, Nip9AutoConfiguration.class, Nip40AutoConfiguration.class}
)
@ConditionalOnRelayEnabled
@ConditionalOnClass({EventStore.class, StoreNostrSupport.class})
@ConditionalOnBean(EventStore.class)
public class NostrRelayStoreAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(NostrSupport.class)
    StoreNostrSupport storeNostrSupport(EventStore store) {
        return new StoreNostrSupport(store);
    }

    // passes events on to subscribers after the interceptors that might still drop them, see the relay's default
    @Bean
    @Order(InterceptorOrder.EVENT_STREAM)
    @ConditionalOnBean(StoreNostrSupport.class)
    @ConditionalOnMissingBean(EventStreamSupport.class)
    StoreEventStreamSupport nostrRelayStoreEventStreamSupport(EventStore store) {
        return new StoreEventStreamSupport(store);
    }

    // subscribers get events of the store after the commit, unless the application has its own EventStreamSupport
    @Bean
    @ConditionalOnBean(StoreNostrSupport.class)
    @ConditionalOnMissingBean(NostrRelayPublisher.class)
    SimpleNostrRelayPublisher storeNostrRelayPublisher(ValidatingEventInterceptor validation, StoreNostrSupport support,
                                                       EventStreamSupport eventStream, EventToSubscribers subscribers) {
        return eventStream instanceof StoreEventStreamSupport
                ? new SimpleNostrRelayPublisher(validation, support::store)
                : new SimpleNostrRelayPublisher(validation, support, subscribers);
    }

    // after the max filter count, well before the subscriptions are added (last)
    @Bean
    @Order(InterceptorOrder.MAX_FILTER_COUNT + 5)
    @ConditionalOnBean(StoreNostrSupport.class)
    @ConditionalOnMissingBean
    SearchUnsupportedInterceptor nostrRelaySearchUnsupportedInterceptor() {
        return new SearchUnsupportedInterceptor();
    }
}
