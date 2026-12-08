package org.tbk.nostr.example.relay.db;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class SqliteConfig {

    // see https://sqlite.org/pragma.html#pragma_optimize
    static final String OPTIMIZE_ON_CONNECTION_INIT_SQL = "PRAGMA optimize=0x10002";

    /**
     * Keeps the query planner statistics of sqlite up to date (sqlite never runs ANALYZE on its own): Without
     * statistics, sqlite may choose an unsuitable index, e.g. scan all events of a kind, instead of looking up
     * events by tag. Runs "PRAGMA optimize" on every new connection, as recommended by sqlite. Connections are
     * recreated after hikari's "max-lifetime", hence this runs periodically.
     *
     * <p>Only applied to sqlite datasources without an explicitly configured init sql.
     */
    @Bean
    static BeanPostProcessor sqliteOptimizeOnConnectionInitBeanPostProcessor() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (bean instanceof HikariDataSource dataSource
                    && dataSource.getJdbcUrl() != null
                    && dataSource.getJdbcUrl().startsWith("jdbc:sqlite:")
                    && dataSource.getConnectionInitSql() == null) {
                    dataSource.setConnectionInitSql(OPTIMIZE_ON_CONNECTION_INIT_SQL);
                }
                return bean;
            }
        };
    }
}
