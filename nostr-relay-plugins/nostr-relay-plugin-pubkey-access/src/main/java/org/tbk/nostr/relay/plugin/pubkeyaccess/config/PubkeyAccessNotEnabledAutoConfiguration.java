package org.tbk.nostr.relay.plugin.pubkeyaccess.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

import java.util.Map;

/**
 * Warns if the plugin is configured, but {@code enabled} is missing.
 */
@Slf4j
@AutoConfiguration
@ConditionalOnBooleanProperty(name = "org.tbk.nostr.relay.enabled", matchIfMissing = true)
class PubkeyAccessNotEnabledAutoConfiguration {

    private static final String PREFIX = "org.tbk.nostr.relay.plugin.pubkey-access";

    @Bean
    static InitializingBean pubkeyAccessNotEnabledCheck(Environment environment) {
        return () -> {
            Map<String, String> properties = Binder.get(environment)
                    .bind(PREFIX, Bindable.mapOf(String.class, String.class))
                    .orElse(Map.of());
            if (!properties.isEmpty() && !properties.containsKey("enabled")) {
                log.warn("{} is configured, but not enabled: everyone may publish events.", PREFIX);
            }
        };
    }
}
