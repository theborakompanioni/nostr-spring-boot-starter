package org.tbk.nostr.example.relay;

import com.zaxxer.hikari.HikariDataSource;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tbk.nostr.example.relay.impl.ExampleConnectionEstablishedHandler;
import org.tbk.nostr.identity.MoreIdentities;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.relay.handler.ConnectionEstablishedHandler;
import org.tbk.nostr.store.sqlite.SqliteDataSources;

@Slf4j
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(NostrRelayExampleApplicationProperties.class)
@RequiredArgsConstructor
class NostrRelayExampleApplicationConfig {

    @NonNull
    private final NostrRelayExampleApplicationProperties properties;

    @Bean
    @ConditionalOnProperty("org.tbk.nostr.example.relay.identity.mnemonics")
    Signer serverSigner() {
        return properties.getIdentity()
                .map(NostrRelayExampleApplicationProperties.IdentityProperties::getSeed)
                .map(MoreIdentities::fromSeed)
                .map(SimpleSigner::fromIdentity)
                .orElseThrow();
    }

    /**
     * Prepares the sqlite database of this application before its first connection is opened: a new file gets its page
     * size, and connections keep the statistics of the query planner up to date.
     */
    @Bean
    static BeanPostProcessor sqliteDataSourceBeanPostProcessor() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessBeforeInitialization(Object bean, String beanName) {
                if (bean instanceof HikariDataSource dataSource && dataSource.getJdbcUrl() != null
                    && dataSource.getJdbcUrl().startsWith("jdbc:sqlite:")) {
                    SqliteDataSources.initializeNewFile(dataSource.getJdbcUrl());
                    dataSource.setConnectionInitSql(SqliteDataSources.OPTIMIZE_ON_CONNECTION_INIT_SQL);
                }
                return bean;
            }
        };
    }

    @Bean
    ConnectionEstablishedHandler exampleConnectionEstablishedHandler() {
        return new ExampleConnectionEstablishedHandler(this.properties);
    }
}
