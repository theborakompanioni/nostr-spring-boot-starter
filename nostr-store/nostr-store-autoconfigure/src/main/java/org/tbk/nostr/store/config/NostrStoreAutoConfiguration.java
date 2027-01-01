package org.tbk.nostr.store.config;

import com.zaxxer.hikari.HikariDataSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.postgres.PostgresEventStores;
import org.tbk.nostr.store.postgres.PostgresListenerConnections;
import org.tbk.nostr.store.postgres.PostgresStoreSettings;
import org.tbk.nostr.store.sqlite.SqliteEventStores;

import java.time.Duration;

/**
 * Creates the event store in a database of the application, or in one of its own: postgres or sqlite.
 *
 * <p>If it cannot be opened, the application starts nevertheless and the log says what to do.
 */
@AutoConfiguration(afterName = {
        "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
        "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration"
})
@ConditionalOnClass(EventStore.class)
@ConditionalOnProperty(value = "org.tbk.nostr.store.enabled", matchIfMissing = true)
@EnableConfigurationProperties(NostrStoreProperties.class)
public class NostrStoreAutoConfiguration {
    private static final Logger log = LoggerFactory.getLogger(NostrStoreAutoConfiguration.class);

    private static final Duration RETRY_INTERVAL = Duration.ofSeconds(10);

    @Bean
    @ConditionalOnMissingBean
    StoreConfig nostrStoreConfig(NostrStoreProperties properties) {
        StoreConfig.Builder config = StoreConfig.builder()
                .initializeSchema(properties.initializeSchema())
                .applyVanishRequests(properties.applyVanishRequests())
                .verifyId(properties.verifyId())
                .deletionRequestsExpire(properties.deletionRequestsExpire())
                .strictTieOrder(properties.strictTieOrder());
        if (properties.deleteChunkSize() != null) {
            config.deleteChunkSize(properties.deleteChunkSize());
        }
        if (properties.maxLimit() != null) {
            config.maxLimit(properties.maxLimit());
        }
        if (properties.defaultLimit() != null) {
            config.defaultLimit(properties.defaultLimit());
        }
        if (properties.maxRanges() != null) {
            config.maxRanges(properties.maxRanges());
        }
        if (properties.queryTimeout() != null) {
            config.queryTimeoutMs(properties.queryTimeout().toMillis());
        }
        return config.build();
    }

    // never created by the first event: that may be within a transaction
    @Bean(destroyMethod = "close")
    @Lazy(false)
    @ConditionalOnMissingBean(EventStore.class)
    @DependsOnDatabaseInitialization
    EventStore nostrEventStore(NostrStoreProperties properties, StoreConfig config, ConfigurableListableBeanFactory beanFactory,
                               ObjectProvider<StoreEngine> engines) {
        StoreOpener opener = new StoreOpener(properties, beanFactory, engines.orderedStream().toList());
        String reason;
        try {
            return opener.open();
        } catch (StoreSetupException e) {
            if (properties.failFast()) {
                throw e;
            }
            reason = e.getMessage();
            log.error("The nostr store is not available, the application starts without it: {}", reason);
            return DeferredEventStore.unavailable(reason, config.applyVanishRequests());
        } catch (RuntimeException e) {
            if (properties.failFast()) {
                throw e;
            }
            reason = e.getMessage();
            log.error("{}. The application starts without it, trying again every {} seconds.", reason, RETRY_INTERVAL.toSeconds(), e);
            return DeferredEventStore.retrying(reason, config.applyVanishRequests(), opener::open, RETRY_INTERVAL);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({SqliteEventStores.class, HikariDataSource.class})
    static class NostrStoreSqliteConfiguration {

        @Bean
        StoreEngine nostrStoreSqliteEngine(NostrStoreProperties properties, StoreConfig config) {
            return new SqliteStoreEngine(properties, config);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({PostgresEventStores.class, HikariDataSource.class})
    static class NostrStorePostgresConfiguration {

        @Bean
        @ConditionalOnMissingBean
        PostgresStoreSettings nostrStorePostgresSettings(NostrStoreProperties properties) {
            PostgresStoreSettings settings = PostgresStoreSettings.defaults();
            if (properties.postgres().liveDelivery() != null) {
                settings = settings.withLiveDelivery(properties.postgres().liveDelivery());
            }
            if (properties.postgres().catchUpWindow() != null) {
                settings = settings.withCatchUpWindow(properties.postgres().catchUpWindow());
            }
            return settings;
        }

        @Bean
        StoreEngine nostrStorePostgresEngine(NostrStoreProperties properties, StoreConfig config, PostgresStoreSettings settings,
                                             ObjectProvider<PostgresListenerConnections> listenerConnections) {
            return new PostgresStoreEngine(properties, config, settings, listenerConnections);
        }
    }
}
