package org.tbk.nostr.relay.plugin.jdbc;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.jdbc.support.JdbcUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.annotation.Nullable;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.function.Function;

/**
 * Reads through the application's datasource, or through a pool of its own.
 */
final class JdbcPluginReads implements PluginReads, AutoCloseable {

    // sqlite-jdbc does not stop slow queries: it only waits for locks that long
    private static final int QUERY_TIMEOUT_SECONDS = 5;

    private static final long CONNECTION_TIMEOUT_MS = 5_000;

    private final DataSource dataSource;

    @Nullable
    private final HikariDataSource reader;

    private JdbcPluginReads(DataSource dataSource, @Nullable HikariDataSource reader) {
        this.dataSource = dataSource;
        this.reader = reader;
    }

    static JdbcPluginReads of(DataSource dataSource) {
        return new JdbcPluginReads(targetOf(dataSource), null);
    }

    /**
     * With a pool of its own for sqlite files, as the application's datasource has a single connection for all writes.
     * This needs WAL mode: otherwise, reads and writes block each other.
     */
    static JdbcPluginReads withSqliteReader(DataSource dataSource, int poolSize) {
        JdbcPluginReads application = of(dataSource);
        String url = application.read(JdbcPluginReads::urlOfSqliteInWalMode);
        return url == null ? application : new JdbcPluginReads(application.dataSource, reader(url, poolSize));
    }

    @Override
    public <T> T read(Function<JdbcOperations, T> query) {
        if (TransactionSynchronizationManager.hasResource(dataSource)) {
            return query.apply(jdbcTemplate(dataSource));
        }
        // not with a JdbcTemplate on the pool: it would hold the connection until the end of a transaction of others
        Connection connection = connect(reader != null ? reader : dataSource);
        try {
            return query.apply(jdbcTemplate(new SingleConnectionDataSource(connection, true)));
        } finally {
            JdbcUtils.closeConnection(connection);
        }
    }

    @Nullable
    HikariDataSource reader() {
        return reader;
    }

    @Override
    public void close() {
        if (reader != null) {
            reader.close();
        }
    }

    // transactions are bound to the target
    private static DataSource targetOf(DataSource dataSource) {
        return dataSource instanceof TransactionAwareDataSourceProxy proxy ? proxy.getTargetDataSource() : dataSource;
    }

    private static Connection connect(DataSource dataSource) {
        try {
            return dataSource.getConnection();
        } catch (SQLException e) {
            throw new CannotGetJdbcConnectionException("Could not get a connection to read", e);
        }
    }

    private static JdbcTemplate jdbcTemplate(DataSource dataSource) {
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        jdbc.setQueryTimeout(QUERY_TIMEOUT_SECONDS);
        return jdbc;
    }

    private static HikariDataSource reader(String url, int poolSize) {
        HikariDataSource reader = new HikariDataSource();
        reader.setJdbcUrl(url);
        reader.setPoolName("NostrRelayPluginSqliteReader");
        reader.setMaximumPoolSize(poolSize);
        reader.setConnectionTimeout(CONNECTION_TIMEOUT_MS);
        // sqlite-jdbc cannot make an open connection read-only
        reader.setConnectionInitSql("PRAGMA query_only = true");
        return reader;
    }

    @Nullable
    private static String urlOfSqliteInWalMode(JdbcOperations jdbc) {
        return jdbc.execute((ConnectionCallback<String>) connection -> {
            if (!"SQLite".equals(connection.getMetaData().getDatabaseProductName())) {
                return null;
            }
            try (Statement statement = connection.createStatement(); ResultSet row = statement.executeQuery("PRAGMA journal_mode")) {
                // never the mode of a database in memory
                return row.next() && "wal".equalsIgnoreCase(row.getString(1)) ? connection.getMetaData().getURL() : null;
            }
        });
    }
}
