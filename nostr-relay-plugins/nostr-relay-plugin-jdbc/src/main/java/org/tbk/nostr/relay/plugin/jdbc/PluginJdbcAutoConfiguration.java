package org.tbk.nostr.relay.plugin.jdbc;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnSingleCandidate;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.tbk.nostr.relay.plugin.Experimental;

import javax.sql.DataSource;

/**
 * Provides {@link PluginReads} for the application's datasource.
 */
@Experimental
@AutoConfiguration(afterName = "org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration")
@ConditionalOnSingleCandidate(DataSource.class)
@EnableConfigurationProperties(PluginJdbcProperties.class)
public class PluginJdbcAutoConfiguration {

    // opens connections: only if a plugin needs it
    @Lazy
    @Bean
    @ConditionalOnMissingBean
    PluginReads pluginReads(DataSource dataSource, PluginJdbcProperties properties) {
        return JdbcPluginReads.withSqliteReader(dataSource, properties.sqliteReaderPoolSize());
    }
}
