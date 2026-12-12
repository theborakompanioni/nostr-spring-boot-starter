package org.tbk.nostr.example.relay.db;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.jdbc.autoconfigure.DataSourceProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.jdbc.datasource.LazyConnectionDataSourceProxy;

import javax.sql.DataSource;

/**
 * Sqlite allows a single writer at a time, but (in WAL mode) any number of concurrent readers, which are not blocked
 * by the writer. Writes use a pool of a single connection ({@code spring.datasource.hikari.*}), read-only transactions
 * ({@code @Transactional(readOnly = true)}) use a separate pool of read-only connections
 * ({@code spring.datasource.reader.hikari.*}).
 *
 * <p>Only applied to sqlite file databases: in-memory databases are not shared between connections.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(SqliteDataSourceConfig.OnSqliteFileDatabase.class)
class SqliteDataSourceConfig {

    static final String READER_POOL_NAME = "SQLiteReaderPool";

    static final String QUERY_ONLY_ON_CONNECTION_INIT_SQL = "PRAGMA query_only = true";

    private static final int DEFAULT_READER_POOL_SIZE = Math.clamp(Runtime.getRuntime().availableProcessors(), 2, 8);

    @Bean
    @ConfigurationProperties("spring.datasource.hikari")
    HikariDataSource sqliteWriterDataSource(DataSourceProperties properties) {
        return properties.initializeDataSourceBuilder().type(HikariDataSource.class).build();
    }

    @Bean
    @ConfigurationProperties("spring.datasource.reader.hikari")
    HikariDataSource sqliteReaderDataSource(HikariDataSource sqliteWriterDataSource) {
        HikariDataSource dataSource = new HikariDataSource();
        sqliteWriterDataSource.copyStateTo(dataSource);
        dataSource.setPoolName(READER_POOL_NAME);
        dataSource.setMaximumPoolSize(DEFAULT_READER_POOL_SIZE);
        dataSource.setMinimumIdle(1);
        // sqlite-jdbc cannot make an open connection read-only (`Connection#setReadOnly`)
        dataSource.setConnectionInitSql(QUERY_ONLY_ON_CONNECTION_INIT_SQL);
        return dataSource;
    }

    /**
     * Routes read-only transactions to the reader pool: the target connection is fetched lazily, i.e. after the
     * transaction has been marked as read-only.
     */
    @Bean
    @Primary
    DataSource dataSource(HikariDataSource sqliteWriterDataSource, HikariDataSource sqliteReaderDataSource) {
        LazyConnectionDataSourceProxy dataSource = new LazyConnectionDataSourceProxy(sqliteWriterDataSource);
        dataSource.setReadOnlyDataSource(sqliteReaderDataSource);
        return dataSource;
    }

    static boolean isFileDatabase(String url) {
        return url.startsWith("jdbc:sqlite:") && !url.contains(":memory:") && !url.contains("mode=memory");
    }

    static class OnSqliteFileDatabase implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String url = context.getEnvironment().getProperty("spring.datasource.url");
            return url != null && isFileDatabase(url);
        }
    }
}
