package org.tbk.nostr.relay.plugin.allowlist.config;

import com.google.protobuf.ByteString;
import fr.acinq.bitcoin.XonlyPublicKey;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.tbk.nostr.nip11.RelayInfoDocument;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.IdList;
import org.tbk.nostr.relay.config.NostrRelayAutoConfiguration;
import org.tbk.nostr.relay.config.nip11.RelayInfoDocumentCustomizer;
import org.tbk.nostr.relay.plugin.allowlist.Allowlist;
import org.tbk.nostr.relay.plugin.allowlist.StaticAllowlist;
import org.tbk.nostr.relay.plugin.allowlist.jdbc.AllowlistSchema;
import org.tbk.nostr.relay.plugin.allowlist.jdbc.JdbcAllowlist;
import org.tbk.nostr.relay.plugin.allowlist.validation.AllowlistValidator;
import org.tbk.nostr.store.EventStore;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;

@Slf4j
@AutoConfiguration
@AutoConfigureBefore(NostrRelayAutoConfiguration.class)
@EnableConfigurationProperties(AllowlistPluginProperties.class)
@ConditionalOnClass(AllowlistValidator.class)
@ConditionalOnProperty("org.tbk.nostr.relay.plugin.allowlist.enabled")
public class AllowlistPluginAutoConfiguration {
    // right after the default validator (order 0), which checks ids, keys and signatures: a forged event never
    // reaches the list or the store lookup
    private static final int VALIDATOR_ORDER = 1;

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(RelayInfoDocument.class)
    static class RelayInfoConfiguration {

        @Bean
        RelayInfoDocumentCustomizer allowlistRelayInfoDocumentCustomizer() {
            return (document, limitation) -> limitation.restrictedWrites(true);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(value = "org.tbk.nostr.relay.plugin.allowlist.source", havingValue = "properties", matchIfMissing = true)
    static class PropertiesSourceConfiguration {

        @Bean
        @ConditionalOnMissingBean
        Allowlist allowlist(AllowlistPluginProperties properties) {
            if (properties.getAllowed().isEmpty()) {
                log.warn("The allowlist is empty: nobody may publish events.");
            }
            return new StaticAllowlist(properties.getAllowed());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({JdbcAllowlist.class, TransactionAwareDataSourceProxy.class})
    @ConditionalOnProperty(value = "org.tbk.nostr.relay.plugin.allowlist.source", havingValue = "database")
    static class DatabaseSourceConfiguration {

        @Bean
        @ConditionalOnMissingBean(Allowlist.class)
        @DependsOnDatabaseInitialization
        JdbcAllowlist allowlist(DataSource dataSource, AllowlistPluginProperties properties) {
            if (properties.getDatabase().isInitializeSchema()) {
                AllowlistSchema.migrate(dataSource, migrations(dataSource));
            }
            Clock clock = Clock.systemUTC();
            JdbcAllowlist allowlist = new TransactionAwareJdbcAllowlist(dataSource, clock);
            Instant now = clock.instant();
            if (allowlist.list().stream().noneMatch(it -> it.expiresAt() == null || it.expiresAt().isAfter(now))) {
                log.warn("The allowlist is empty: nobody may publish events.");
            }
            return allowlist;
        }

        @Bean(destroyMethod = "close")
        AllowlistRefresher allowlistRefresher(ObjectProvider<JdbcAllowlist> allowlist, AllowlistPluginProperties properties) {
            return new AllowlistRefresher(allowlist.getIfAvailable(), properties.getDatabase().getRefreshInterval());
        }

        private static String migrations(DataSource dataSource) {
            try (Connection connection = dataSource.getConnection()) {
                String product = connection.getMetaData().getDatabaseProductName();
                return switch (product) {
                    case "SQLite" -> AllowlistSchema.SQLITE;
                    case "PostgreSQL" -> AllowlistSchema.POSTGRES;
                    default -> throw new IllegalStateException("The allowlist supports postgres and sqlite, not: " + product);
                };
            } catch (SQLException e) {
                throw new IllegalStateException("Could not detect the database: " + e.getMessage(), e);
            }
        }
    }

    /**
     * With an event store that applies requests to vanish, a request passes for authors that have events.
     */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(EventStore.class)
    static class EventStoreConfiguration {

        @Bean
        @ConditionalOnMissingBean
        @Order(VALIDATOR_ORDER)
        AllowlistValidator allowlistValidator(Allowlist allowlist, ObjectProvider<EventStore> store) {
            return new AllowlistValidator(allowlist, pubkey -> mayVanish(store.getIfAvailable(), pubkey));
        }

        // refused if the store does not apply requests to vanish: it would keep them as events, unlimited for unlisted authors
        private static boolean mayVanish(EventStore store, XonlyPublicKey pubkey) {
            if (store == null || !store.appliesVanish()) {
                return false;
            }
            Filter filter = Filter.newBuilder()
                    .setAuthors(IdList.newBuilder().addValues(ByteString.copyFrom(pubkey.value.toByteArray())))
                    .setLimit(1)
                    .build();
            return !store.query(filter).isEmpty();
        }
    }

    @Bean
    @ConditionalOnMissingBean
    @Order(VALIDATOR_ORDER)
    AllowlistValidator allowlistValidator(Allowlist allowlist) {
        return new AllowlistValidator(allowlist, pubkey -> false);
    }

    /**
     * Without the jdbc module (or spring-jdbc), the database source cannot be served.
     */
    @Bean
    @ConditionalOnMissingBean(Allowlist.class)
    @ConditionalOnProperty(value = "org.tbk.nostr.relay.plugin.allowlist.source", havingValue = "database")
    Allowlist allowlistWithoutJdbcModule() {
        throw new IllegalStateException("source database needs the module nostr-relay-plugin-allowlist-jdbc");
    }
}
