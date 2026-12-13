package org.tbk.nostr.store.config;

import com.zaxxer.hikari.HikariDataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.migration.JavaMigration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.config.NostrStoreProperties.InitializeSchema;
import org.tbk.nostr.store.postgres.PostgresDialect;
import org.tbk.nostr.store.postgres.PostgresEventStores;
import org.tbk.nostr.store.postgres.PostgresStoreSettings;
import org.tbk.nostr.store.spi.StoreDialect;
import org.tbk.nostr.store.sqlite.SqliteDataSources;
import org.tbk.nostr.store.sqlite.SqliteDialect;
import org.tbk.nostr.store.sqlite.SqliteEventStores;

import javax.sql.DataSource;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Arrays;

/**
 * Creates the event store on the application's datasource: postgres or sqlite, by its url.
 */
@AutoConfiguration(afterName = {
        "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration",
        "org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration"
})
@ConditionalOnClass({EventStore.class, DataSource.class, DataSourceProperties.class})
@ConditionalOnProperty(value = "org.tbk.nostr.store.enabled", matchIfMissing = true)
@EnableConfigurationProperties(NostrStoreProperties.class)
public class NostrStoreAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    StoreConfig nostrStoreConfig(NostrStoreProperties properties) {
        StoreConfig.Builder config = StoreConfig.builder()
                .clientMode(properties.clientMode())
                .vanishEnabled(properties.vanishEnabled())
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

    static boolean usesFlyway(NostrStoreProperties properties, Environment environment, boolean flywayPresent) {
        return switch (properties.initializeSchema()) {
            case FLYWAY -> true;
            case AUTO -> flywayPresent && environment.getProperty("spring.flyway.enabled", Boolean.class, true);
            default -> false;
        };
    }

    private static boolean createsSchema(NostrStoreProperties properties, Environment environment, boolean flywayPresent) {
        return properties.initializeSchema() == InitializeSchema.CREATE_IF_MISSING
               || (properties.initializeSchema() == InitializeSchema.AUTO && !usesFlyway(properties, environment, flywayPresent));
    }

    private static boolean isFlywayPresent(ObjectProvider<?> flywayCustomizers) {
        return flywayCustomizers.stream().findAny().isPresent();
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({Flyway.class, FlywayConfigurationCustomizer.class})
    static class NostrStoreFlywayConfiguration {

        /**
         * Adds the store's migration to the ones of the application.
         */
        @Bean
        FlywayConfigurationCustomizer nostrStoreFlywayConfigurationCustomizer(NostrStoreProperties properties,
                                                                              ObjectProvider<DataSourceProperties> dataSourceProperties,
                                                                              Environment environment) {
            return configuration -> {
                DataSourceProperties dataSource = dataSourceProperties.getIfAvailable();
                if (dataSource == null || !usesFlyway(properties, environment, true)) {
                    return;
                }
                StoreDialect dialect = switch (StoreDatabaseType.fromUrl(dataSource.determineUrl())) {
                    case POSTGRES -> new PostgresDialect();
                    case SQLITE -> new SqliteDialect();
                };
                JavaMigration[] existing = configuration.getJavaMigrations();
                JavaMigration[] migrations = Arrays.copyOf(existing, existing.length + 1);
                migrations[existing.length] = new NostrStoreMigration(properties.flywayVersion(), dialect, properties.clientMode());
                configuration.javaMigrations(migrations);
            };
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({SqliteEventStores.class, HikariDataSource.class})
    @ConditionalOnProperty(value = "spring.datasource.url", matchIfMissing = false)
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
        @Bean(destroyMethod = "close")
        @ConditionalOnMissingBean(EventStore.class)
        @ConditionalOnBean(DataSource.class)
        @ConditionalOnProperty(value = "spring.datasource.url", matchIfMissing = false)
        @org.springframework.context.annotation.Conditional(OnDatabaseType.Sqlite.class)
        @DependsOnDatabaseInitialization
        EventStore nostrSqliteEventStore(DataSource dataSource,
                                         DataSourceProperties dataSourceProperties,
                                         NostrStoreProperties properties,
                                         StoreConfig config,
                                         Environment environment,
                                         ObjectProvider<FlywayMarker> flyway) throws SQLException {
            String url = dataSourceProperties.determineUrl();
            if (dataSource.isWrapperFor(HikariDataSource.class) && dataSource.unwrap(HikariDataSource.class).getMaximumPoolSize() != 1) {
                throw new IllegalStateException("Sqlite allows a single writer: set spring.datasource.hikari.maximum-pool-size to 1");
            }
            if (createsSchema(properties, environment, isFlywayPresent(flyway))) {
                SqliteEventStores.createSchemaIfMissing(dataSource, config.clientMode());
            }
            HikariDataSource reader = null;
            if (SqliteDataSources.isFileDatabase(url)) {
                SqliteDataSources.requireWalMode(dataSource);
                int readers = properties.sqlite().readerPoolSize() != null
                        ? properties.sqlite().readerPoolSize()
                        : SqliteDataSources.defaultReaderPoolSize();
                reader = SqliteDataSources.reader(url, readers);
            }
            HikariDataSource readerOrNull = reader;
            return SqliteEventStores.open(dataSource, reader, config, () -> {
                if (readerOrNull != null) {
                    readerOrNull.close();
                }
            });
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(PostgresEventStores.class)
    static class NostrStorePostgresConfiguration {

        /**
         * Uses the application's datasource, and one more connection that listens for the events of other
         * processes.
         */
        @Bean(destroyMethod = "close")
        @ConditionalOnMissingBean(EventStore.class)
        @ConditionalOnBean(DataSource.class)
        @org.springframework.context.annotation.Conditional(OnDatabaseType.Postgres.class)
        @DependsOnDatabaseInitialization
        EventStore nostrPostgresEventStore(DataSource dataSource,
                                           DataSourceProperties dataSourceProperties,
                                           NostrStoreProperties properties,
                                           StoreConfig config,
                                           Environment environment,
                                           ObjectProvider<FlywayMarker> flyway) {
            if (createsSchema(properties, environment, isFlywayPresent(flyway))) {
                PostgresEventStores.createSchemaIfMissing(dataSource, config.clientMode());
            }
            PostgresStoreSettings defaults = PostgresStoreSettings.defaults();
            PostgresStoreSettings settings = new PostgresStoreSettings(
                    properties.postgres().liveDelivery() == null ? defaults.liveDelivery() : properties.postgres().liveDelivery(),
                    properties.postgres().catchUpWindow() == null ? defaults.catchUpWindow() : properties.postgres().catchUpWindow(),
                    defaults.reconnectDelayMs(),
                    (int) Math.ceil(config.queryTimeoutMs() / 1000.0));
            String url = dataSourceProperties.determineUrl();
            String username = dataSourceProperties.determineUsername();
            String password = dataSourceProperties.determinePassword();
            return PostgresEventStores.open(dataSource, () -> DriverManager.getConnection(url, username, password), config, settings, () -> {
            });
        }
    }

    /**
     * Present if the application runs flyway.
     */
    record FlywayMarker() {
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass({Flyway.class, FlywayConfigurationCustomizer.class})
    @ConditionalOnBean(Flyway.class)
    static class NostrStoreFlywayMarkerConfiguration {
        @Bean
        FlywayMarker nostrStoreFlywayMarker() {
            return new FlywayMarker();
        }
    }
}
