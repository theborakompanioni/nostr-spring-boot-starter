package org.tbk.nostr.relay.config.nip62;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.tbk.nostr.relay.config.ConditionalOnRelayEnabled;
import org.tbk.nostr.relay.config.NostrRelayAutoConfiguration;
import org.tbk.nostr.relay.config.NostrRelayProperties;
import org.tbk.nostr.relay.interceptor.InterceptorOrder;
import org.tbk.nostr.relay.nip62.interceptor.VanishRequestInterceptor;
import org.tbk.nostr.relay.nip62.validation.VanishRequestValidator;
import org.tbk.nostr.relay.validation.VanishRequestUnsupportedValidator;

import java.util.List;

/**
 * Requests to vanish (kind 62) are refused, unless NIP-62 is enabled: then they are checked.
 */
@Slf4j
@AutoConfiguration
@ConditionalOnRelayEnabled
@AutoConfigureBefore(NostrRelayAutoConfiguration.class)
@EnableConfigurationProperties({Nip62Properties.class, NostrRelayProperties.class})
@ConditionalOnClass(VanishRequestUnsupportedValidator.class)
class Nip62AutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(type = "org.tbk.nostr.relay.nip62.validation.VanishRequestValidator")
    VanishRequestUnsupportedValidator nostrRelayVanishRequestUnsupportedValidator() {
        return new VanishRequestUnsupportedValidator();
    }

    // whether or not enabled: applications may accept requests with their own validator
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(VanishRequestInterceptor.class)
    static class VanishRequestInterceptorConfiguration {

        @Bean
        @ConditionalOnMissingBean
        @Order(InterceptorOrder.VANISH)
        VanishRequestInterceptor nostrRelayVanishRequestInterceptor() {
            return new VanishRequestInterceptor();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(VanishRequestValidator.class)
    @ConditionalOnProperty(value = "org.tbk.nostr.nip62.enabled")
    static class VanishRequestValidatorConfiguration {

        @Bean
        @ConditionalOnMissingBean
        VanishRequestValidator nostrRelayVanishRequestValidator(NostrRelayProperties relayProperties) {
            List<String> hosts = relayProperties.getHosts();
            if (hosts.isEmpty()) {
                log.warn("NIP-62: 'org.tbk.nostr.relay.hosts' is not set. Only requests to vanish addressed to all relays "
                         + "are applied.");
            } else {
                log.info("NIP-62: requests to vanish are applied if addressed to {} or all relays.", hosts);
            }
            return new VanishRequestValidator(hosts);
        }
    }
}
