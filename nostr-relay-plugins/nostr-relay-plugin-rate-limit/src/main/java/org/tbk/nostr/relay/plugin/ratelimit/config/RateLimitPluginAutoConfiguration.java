package org.tbk.nostr.relay.plugin.ratelimit.config;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.tbk.nostr.relay.plugin.ratelimit.RateLimitPolicy;

@AutoConfiguration
@ConditionalOnBooleanProperty(name = "org.tbk.nostr.relay.enabled", matchIfMissing = true)
@EnableConfigurationProperties(RateLimitPluginProperties.class)
@ConditionalOnProperty("org.tbk.nostr.relay.plugin.rate-limit.enabled")
class RateLimitPluginAutoConfiguration {

    @Bean
    RateLimitPolicy rateLimitPolicy(RateLimitPluginProperties properties) {
        return new RateLimitPolicy(properties.eventsPerIp(), properties.requestsPerIp(), properties.eventsPerPubkey().orElse(null));
    }
}
