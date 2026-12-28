package org.tbk.nostr.relay.plugin.allowlist.config;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

/**
 * Fails startup if the former prefix of the plugin is still configured: the plugin would be off.
 */
@AutoConfiguration
public class AllowlistLegacyPropertiesAutoConfiguration {
    private static final String LEGACY_PREFIX = "org.tbk.nostr.plugin.allowlist";

    @Bean
    static InitializingBean allowlistLegacyPropertiesCheck(Environment environment) {
        return () -> {
            if (Binder.get(environment).bind(LEGACY_PREFIX, Bindable.mapOf(String.class, String.class)).isBound()) {
                throw new IllegalStateException(LEGACY_PREFIX + " is no longer read: use org.tbk.nostr.relay.plugin.allowlist (with enabled: true)");
            }
        };
    }
}
