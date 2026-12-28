package org.tbk.nostr.store.config;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.ClassUtils;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.postgres.HikariListenerConnections;
import org.tbk.nostr.store.postgres.PostgresEventStores;
import org.tbk.nostr.store.postgres.PostgresListenerConnections;
import org.tbk.nostr.store.postgres.PostgresStoreSettings;
import org.tbk.nostr.store.sqlite.SqliteDataSources;
import org.tbk.nostr.store.sqlite.SqliteEventStores;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * Creates the event store on the application's datasource: postgres or sqlite, as reported by its connections.
 */
@AutoConfiguration(afterName = {
        "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
        "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration"
})
@ConditionalOnClass({EventStore.class, DataSource.class, DataSourceProperties.class})
@ConditionalOnProperty(value = "org.tbk.nostr.store.enabled", matchIfMissing = true)
@EnableConfigurationProperties(NostrStoreProperties.class)
public class NostrStoreAutoConfiguration {
    private static final String SQLITE = "SQLite";
    private static final String POSTGRES = "PostgreSQL";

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

    /**
     * The store on the engine of the application's datasource, as reported by its connections.
     */
    @Bean(destroyMethod = "close")
    @ConditionalOnMissingBean(EventStore.class)
    @ConditionalOnBean(DataSource.class)
    @DependsOnDatabaseInitialization
    EventStore nostrEventStore(DataSource dataSource, ObjectProvider<StoreEngine> engines) throws SQLException {
        String productName;
        try (Connection connection = dataSource.getConnection()) {
            productName = connection.getMetaData().getDatabaseProductName();
        }
        StoreEngine engine = engines.orderedStream()
                .filter(it -> it.productName().equals(productName))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException(switch (productName) {
                    case SQLITE -> "The nostr store needs the module nostr-store-sqlite for SQLite";
                    case POSTGRES -> "The nostr store needs the module nostr-store-postgres for PostgreSQL";
                    default -> "The nostr store supports postgres and sqlite, not: " + productName;
                }));
        return engine.open(dataSource);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({SqliteEventStores.class, HikariDataSource.class})
    static class NostrStoreSqliteConfiguration {

        /**
         * Prepares sqlite pools before they open their first connection: a new database file gets its page size,
         * and connections without init sql keep the statistics of the query planner up to date.
         */
        @Bean
        static BeanPostProcessor nostrStoreSqliteDataSourceBeanPostProcessor() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessBeforeInitialization(Object bean, String beanName) {
                    if (bean instanceof HikariDataSource dataSource && dataSource.getJdbcUrl() != null
                        && dataSource.getJdbcUrl().startsWith("jdbc:sqlite:")) {
                        SqliteDataSources.initializeNewFile(dataSource.getJdbcUrl());
                        if (dataSource.getConnectionInitSql() == null) {
                            dataSource.setConnectionInitSql(SqliteDataSources.OPTIMIZE_ON_CONNECTION_INIT_SQL);
                        }
                    }
                    return bean;
                }
            };
        }

        /**
         * Writes go through the application's datasource, which must be a pool of one connection; reads through
         * a pool of read-only connections (file databases only).
         */
        @Bean
        StoreEngine nostrStoreSqliteEngine(NostrStoreProperties properties, StoreConfig config) {
            return new StoreEngine() {
                @Override
                public String productName() {
                    return SQLITE;
                }

                @Override
                public EventStore open(DataSource dataSource) throws SQLException {
                    String url;
                    if (dataSource.isWrapperFor(HikariDataSource.class)) {
                        HikariDataSource hikari = dataSource.unwrap(HikariDataSource.class);
                        if (hikari.getMaximumPoolSize() != 1) {
                            throw new IllegalStateException("Sqlite allows a single writer: set spring.datasource.hikari.maximum-pool-size to 1");
                        }
                        url = hikari.getJdbcUrl();
                    } else {
                        try (Connection connection = dataSource.getConnection()) {
                            url = connection.getMetaData().getURL();
                        }
                    }
                    int readers = properties.sqlite().readerPoolSize() != null
                            ? properties.sqlite().readerPoolSize()
                            : SqliteDataSources.defaultReaderPoolSize();
                    return SqliteEventStores.open(dataSource, url, config, readers, () -> {
                    });
                }
            };
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(PostgresEventStores.class)
    static class NostrStorePostgresConfiguration {

        /**
         * Uses the application's datasource, and one more connection that listens for the events of other
         * processes: opened by the {@link PostgresListenerConnections} bean if there is one, else beside a Hikari
         * pool with all its settings, else taken from the datasource.
         */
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
        StoreEngine nostrStorePostgresEngine(StoreConfig config, PostgresStoreSettings settings,
                                             ObjectProvider<PostgresListenerConnections> listenerConnections) {
            return new StoreEngine() {
                @Override
                public String productName() {
                    return POSTGRES;
                }

                @Override
                public EventStore open(DataSource dataSource) throws SQLException {
                    PostgresListenerConnections custom = listenerConnections.getIfAvailable();
                    if (custom != null || !settings.liveDelivery()) {
                        return PostgresEventStores.open(dataSource, custom, config, settings, () -> {
                        });
                    }
                    // a connection of the pool would stay taken, and go back to it still listening
                    if (ClassUtils.isPresent("com.zaxxer.hikari.HikariDataSource", null)
                        && dataSource.isWrapperFor(HikariDataSource.class)) {
                        HikariListenerConnections beside = new HikariListenerConnections(dataSource.unwrap(HikariDataSource.class));
                        return PostgresEventStores.open(dataSource, beside, config, settings, beside::close);
                    }
                    return PostgresEventStores.open(dataSource, dataSource::getConnection, config, settings, () -> {
                    });
                }
            };
        }
    }
}
