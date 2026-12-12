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
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Sqlite allows a single writer at a time, but (in WAL mode) any number of concurrent readers, which are not blocked
 * by the writer. Writes use a pool of a single connection ({@code spring.datasource.hikari.*}), read-only transactions
 * ({@code @Transactional(readOnly = true)}) use a separate pool of read-only connections
 * ({@code spring.datasource.reader.hikari.*}).
 *
 * <p>Only applied to sqlite file databases (in WAL mode, see the datasource url): in-memory databases are not shared
 * between connections. The readers must keep {@code PRAGMA query_only} as connection init sql.
 */
@Configuration(proxyBeanMethods = false)
@Conditional(SqliteDataSourceConfig.OnSqliteFileDatabase.class)
class SqliteDataSourceConfig {

    static final String READER_POOL_NAME = "SQLiteReaderPool";

    static final String QUERY_ONLY_ON_CONNECTION_INIT_SQL = "PRAGMA query_only = true";

    // sqlite-jdbc calls native code, which pins the carrier of a virtual thread: leave carriers for the writer and I/O
    private static final int DEFAULT_READER_POOL_SIZE = Math.clamp(Runtime.getRuntime().availableProcessors() - 2, 1, 8);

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
        requireWalMode(sqliteWriterDataSource);
        LazyConnectionDataSourceProxy dataSource = new LazyConnectionDataSourceProxy(sqliteWriterDataSource);
        dataSource.setReadOnlyDataSource(sqliteReaderDataSource);
        return dataSource;
    }

    /**
     * In other journal modes, readers and the writer block each other (and fail with {@code SQLITE_BUSY}).
     */
    static void requireWalMode(DataSource dataSource) {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("PRAGMA journal_mode")) {
            String journalMode = resultSet.next() ? resultSet.getString(1) : null;
            if (!"wal".equalsIgnoreCase(journalMode)) {
                throw new IllegalStateException("Sqlite file databases must use WAL mode (journal mode is '%s'): add journal_mode=WAL to spring.datasource.url"
                        .formatted(journalMode));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot read the journal mode of the sqlite database", e);
        }
    }

    static boolean isFileDatabase(String url) {
        String name = url.startsWith("jdbc:sqlite:") ? url.substring("jdbc:sqlite:".length()) : "";
        // an empty name is a private temporary database per connection
        return !name.isEmpty() && !name.startsWith("?") && !name.contains(":memory:") && !name.contains("mode=memory");
    }

    static class OnSqliteFileDatabase implements Condition {
        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            String url = context.getEnvironment().getProperty("spring.datasource.url");
            return url != null && isFileDatabase(url);
        }
    }
}
