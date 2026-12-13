package org.tbk.nostr.relay.config.nip62;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.tbk.nostr.store.StoreConfig;

/**
 * Warns if the store applies requests to vanish (kind 62) that the relay does not check.
 */
@Slf4j
@AutoConfiguration(
        after = Nip62AutoConfiguration.class,
        afterName = "org.tbk.nostr.store.config.NostrStoreAutoConfiguration"
)
@ConditionalOnClass(StoreConfig.class)
@ConditionalOnBean(StoreConfig.class)
@ConditionalOnMissingBean(type = "org.tbk.nostr.relay.nip62.validation.VanishRequestValidator")
class Nip62StoreAutoConfiguration {

    @Bean
    InitializingBean uncheckedVanishRequestWarning(StoreConfig config) {
        return () -> {
            if (config.vanishEnabled()) {
                log.warn("NIP-62: the store applies requests to vanish, but the relay does not check them: every kind 62 "
                         + "is applied, also without relay tag. Set 'org.tbk.nostr.nip62.enabled' to true, or "
                         + "'org.tbk.nostr.store.vanish-enabled' to false.");
            }
        };
    }
}
