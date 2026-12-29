package org.tbk.nostr.relay.plugin.pubkeyaccess.config;

import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;

import java.util.List;

/**
 * Fails startup if properties of the former allowlist plugin are configured: the relay would accept events of everyone.
 */
@AutoConfiguration
class AllowlistLegacyPropertiesAutoConfiguration {

    private static final List<String> LEGACY_PREFIXES = List.of(
            "org.tbk.nostr.plugin.allowlist",
            "org.tbk.nostr.relay.plugin.allowlist");

    @Bean
    static InitializingBean allowlistLegacyPropertiesCheck(Environment environment) {
        return () -> LEGACY_PREFIXES.forEach(prefix -> {
            if (Binder.get(environment).bind(prefix, Bindable.mapOf(String.class, String.class)).isBound()) {
                throw new IllegalStateException(prefix + " is no longer read: use org.tbk.nostr.relay.plugin.pubkey-access (with enabled: true)");
            }
        });
    }
}
