package org.tbk.nostr.relay.config.nip62;

import com.google.protobuf.ByteString;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.tbk.nostr.relay.config.ConditionalOnRelayEnabled;
import org.tbk.nostr.relay.config.NostrRelaySetupException;
import org.tbk.nostr.base.Kinds;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.IdList;
import org.tbk.nostr.relay.interceptor.AccessControlExemption;
import org.tbk.nostr.relay.nip62.validation.VanishRequestValidator;
import org.tbk.nostr.store.EventStore;

/**
 * Requests to vanish (kind 62) on a relay with a store: startup fails if they are accepted but not applied, and
 * they are exempt from access control if they concern the store.
 */
@AutoConfiguration(
        after = Nip62AutoConfiguration.class,
        afterName = "org.tbk.nostr.store.config.NostrStoreAutoConfiguration"
)
@ConditionalOnRelayEnabled
@ConditionalOnClass({EventStore.class, VanishRequestValidator.class})
@ConditionalOnBean({EventStore.class, VanishRequestValidator.class})
class Nip62StoreAutoConfiguration {

    // nobody asks for it
    @Bean
    @Lazy(false)
    InitializingBean nostrRelayAppliedVanishRequestsCheck(EventStore store) {
        return () -> {
            if (!store.appliesVanish()) {
                throw new NostrRelaySetupException("NIP-62: requests to vanish are accepted, but the store does not apply them",
                        "set 'org.tbk.nostr.store.apply-vanish-requests' to true, or "
                        + "'org.tbk.nostr.nip62.enabled' to false");
            }
        };
    }

    /**
     * Applies to authors with events, and to those that have vanished: they may repeat their request. Requests of
     * others are not exempt: anyone could fill the store with them.
     */
    @Bean
    AccessControlExemption nostrRelayVanishRequestExemption(EventStore store) {
        return event -> event.getKind() == Kinds.kindRequestToVanish.getValue()
                        && (store.isVanished(event.getPubkey().toByteArray()) || hasEvents(store, event.getPubkey()));
    }

    private static boolean hasEvents(EventStore store, ByteString pubkey) {
        return !store.query(Filter.newBuilder()
                .setAuthors(IdList.newBuilder().addValues(pubkey))
                .setLimit(1)
                .build()).isEmpty();
    }
}
