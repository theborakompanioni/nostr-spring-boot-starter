package org.tbk.nostr.relay.config.nip62;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.tbk.nostr.relay.config.NostrRelayAutoConfiguration;
import org.tbk.nostr.relay.config.NostrRelayProperties;
import org.tbk.nostr.relay.nip62.validation.VanishRequestValidator;

import java.util.List;

@Slf4j
@AutoConfiguration
@AutoConfigureBefore(NostrRelayAutoConfiguration.class)
@EnableConfigurationProperties({Nip62Properties.class, NostrRelayProperties.class})
@ConditionalOnClass(VanishRequestValidator.class)
@ConditionalOnProperty(value = "org.tbk.nostr.nip62.enabled")
class Nip62AutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    VanishRequestValidator vanishRequestValidator(NostrRelayProperties relayProperties) {
        List<String> hosts = relayProperties.getHosts();
        if (hosts.isEmpty()) {
            log.warn("NIP-62: 'org.tbk.nostr.relay.hosts' is not set. Every request to vanish is applied, "
                     + "also those addressed to other relays.");
        } else {
            log.info("NIP-62: requests to vanish are applied if addressed to {} or all relays.", hosts);
        }
        return new VanishRequestValidator(hosts);
    }
}
