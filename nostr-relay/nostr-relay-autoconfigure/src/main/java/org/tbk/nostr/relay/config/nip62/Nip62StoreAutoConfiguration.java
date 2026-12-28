package org.tbk.nostr.relay.config.nip62;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Bean;
import org.tbk.nostr.relay.nip62.validation.VanishRequestValidator;
import org.tbk.nostr.store.EventStore;

/**
 * Fails startup if the relay accepts requests to vanish (kind 62) that the store does not apply.
 */
@AutoConfiguration(
        after = Nip62AutoConfiguration.class,
        afterName = "org.tbk.nostr.store.config.NostrStoreAutoConfiguration"
)
@ConditionalOnClass({EventStore.class, VanishRequestValidator.class})
@ConditionalOnBean({EventStore.class, VanishRequestValidator.class})
class Nip62StoreAutoConfiguration {

    @Bean
    InitializingBean appliedVanishRequestsCheck(EventStore store) {
        return () -> {
            if (!store.appliesVanish()) {
                throw new IllegalStateException("NIP-62: requests to vanish are accepted, but the store does not apply them: "
                                                + "set 'org.tbk.nostr.store.apply-vanish-requests' to true, or "
                                                + "'org.tbk.nostr.nip62.enabled' to false");
            }
        };
    }
}
