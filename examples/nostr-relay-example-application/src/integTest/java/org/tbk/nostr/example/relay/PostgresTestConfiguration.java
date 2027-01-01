package org.tbk.nostr.example.relay;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.test.context.DynamicPropertyRegistrar;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * One Postgres, shared by all tests that are not on SQLite.
 */
@Configuration(proxyBeanMethods = false)
@Profile("!sqlite-test")
class PostgresTestConfiguration {
    // postgres:18.7-alpine3.25
    private static final PostgreSQLContainer CONTAINER = new PostgreSQLContainer("postgres@sha256:8b91ad9fee480dd9c050dd82285299bd6922db2a7cf19afb00fdb936ec561ce5");

    static {
        CONTAINER.start();
    }

    @Bean
    DynamicPropertyRegistrar postgresProperties() {
        return registry -> {
            registry.add("spring.datasource.url", CONTAINER::getJdbcUrl);
            registry.add("spring.datasource.username", CONTAINER::getUsername);
            registry.add("spring.datasource.password", CONTAINER::getPassword);
        };
    }
}
