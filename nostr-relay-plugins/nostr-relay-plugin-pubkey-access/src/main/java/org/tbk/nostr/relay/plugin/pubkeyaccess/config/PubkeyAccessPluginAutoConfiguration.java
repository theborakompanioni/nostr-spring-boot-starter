package org.tbk.nostr.relay.plugin.pubkeyaccess.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tbk.nostr.relay.plugin.PubkeyAccess;
import org.tbk.nostr.relay.plugin.RelayInfoContributor;
import org.tbk.nostr.relay.plugin.jdbc.PluginSchema;
import org.tbk.nostr.relay.plugin.pubkeyaccess.PubkeyAccessPolicy;
import org.tbk.nostr.relay.plugin.pubkeyaccess.StaticPubkeyAccess;
import org.tbk.nostr.relay.plugin.pubkeyaccess.config.PubkeyAccessPluginProperties.Mode;
import org.tbk.nostr.relay.plugin.pubkeyaccess.jdbc.JdbcPubkeyAccess;

import javax.sql.DataSource;
import java.time.Clock;

@Slf4j
@AutoConfiguration
@EnableConfigurationProperties(PubkeyAccessPluginProperties.class)
@ConditionalOnProperty("org.tbk.nostr.relay.plugin.pubkey-access.enabled")
class PubkeyAccessPluginAutoConfiguration {

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(value = "org.tbk.nostr.relay.plugin.pubkey-access.source", havingValue = "properties", matchIfMissing = true)
    static class PropertiesSourceConfiguration {

        @Bean
        @ConditionalOnMissingBean(PubkeyAccess.class)
        StaticPubkeyAccess pubkeyAccess(PubkeyAccessPluginProperties properties) {
            return new StaticPubkeyAccess(properties.allowedKeys(), properties.bannedKeys());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(value = "org.tbk.nostr.relay.plugin.pubkey-access.source", havingValue = "database")
    static class DatabaseSourceConfiguration {

        @Bean
        @ConditionalOnMissingBean(PubkeyAccess.class)
        @DependsOnDatabaseInitialization
        JdbcPubkeyAccess pubkeyAccess(DataSource dataSource, PubkeyAccessPluginProperties properties) {
            if (properties.getDatabase().isInitializeSchema()) {
                PluginSchema.migrate(dataSource, "pubkey_access", JdbcPubkeyAccess.class);
            }
            return new JdbcPubkeyAccess(dataSource, Clock.systemUTC());
        }

        @Bean
        @ConditionalOnBean(JdbcPubkeyAccess.class)
        PubkeyAccessRefresher pubkeyAccessRefresher(JdbcPubkeyAccess access, PubkeyAccessPluginProperties properties) {
            return new PubkeyAccessRefresher(access, properties.getDatabase().getRefreshInterval());
        }
    }

    @Bean
    PubkeyAccessPolicy pubkeyAccessPolicy(PubkeyAccess access, PubkeyAccessPluginProperties properties) {
        boolean restricted = properties.getMode() == Mode.RESTRICTED;
        if (restricted && !access.allowed().iterator().hasNext()) {
            log.warn("No pubkey is allowed: nobody may publish events.");
        }
        return new PubkeyAccessPolicy(access, restricted);
    }

    @Bean
    RelayInfoContributor pubkeyAccessRelayInfoContributor(PubkeyAccessPluginProperties properties) {
        return relayInfo -> {
            if (properties.getMode() == Mode.RESTRICTED) {
                relayInfo.restrictedWrites();
            }
        };
    }
}
