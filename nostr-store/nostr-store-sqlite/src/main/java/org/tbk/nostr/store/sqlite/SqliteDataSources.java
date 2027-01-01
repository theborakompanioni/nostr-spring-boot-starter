package org.tbk.nostr.store.sqlite;

import com.zaxxer.hikari.HikariDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * Connection pools for SQLite: one connection for writing, and - for file databases - a pool of read-only
 * connections, which the writer does not block in WAL mode.
 */
public final class SqliteDataSources {
    public static final String WRITER_POOL_NAME = "NostrStoreSqliteWriter";
    public static final String READER_POOL_NAME = "NostrStoreSqliteReader";

    /**
     * Keeps the statistics of the query planner up to date. Run on every new writer connection, which the maximum
     * lifetime of the pool makes periodic. See <a href="https://sqlite.org/pragma.html#pragma_optimize">PRAGMA optimize</a>.
     */
    public static final String OPTIMIZE_ON_CONNECTION_INIT_SQL = "PRAGMA optimize=0x10002";

    // sqlite-jdbc cannot make an open connection read-only
    public static final String QUERY_ONLY_ON_CONNECTION_INIT_SQL = "PRAGMA query_only = true";

    public static final String DEFAULT_URL_SETTINGS =
            "journal_mode=WAL&synchronous=FULL&temp_store=MEMORY&page_size=32768&mmap_size=30000000000&busy_timeout=5000";

    private static final Duration DEFAULT_MAX_LIFETIME = Duration.ofMinutes(1);

    // a file needs none, and Hikari's default is longer than the lifetime
    private static final long NO_KEEPALIVE = 0;

    private SqliteDataSources() {
        throw new UnsupportedOperationException();
    }

    /**
     * sqlite-jdbc calls native code, which pins the carrier of a virtual thread: carriers are left for the writer
     * and for I/O.
     */
    public static int defaultReaderPoolSize() {
        return Math.clamp(Runtime.getRuntime().availableProcessors() - 2, 1, 8);
    }

    /**
     * @param file the path of the database file
     * @return a url with the default settings of the store
     */
    public static String defaultUrl(String file) {
        return "jdbc:sqlite:" + file + "?" + DEFAULT_URL_SETTINGS;
    }

    /**
     * Adds the default settings of the store that the url does not name itself (file databases only).
     */
    public static String withDefaultSettings(String url) {
        if (!isFileDatabase(url)) {
            return url;
        }
        int query = url.indexOf('?');
        Set<String> present = new HashSet<>();
        if (query >= 0) {
            for (String setting : url.substring(query + 1).split("&")) {
                present.add(setting.split("=", 2)[0].toLowerCase(Locale.ROOT));
            }
        }
        StringBuilder result = new StringBuilder(url);
        char separator = query < 0 ? '?' : '&';
        for (String setting : DEFAULT_URL_SETTINGS.split("&")) {
            if (!present.contains(setting.split("=", 2)[0])) {
                result.append(separator).append(setting);
                separator = '&';
            }
        }
        return result.toString();
    }

    public static HikariDataSource writer(String url) {
        initializeNewFile(url);
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(url);
        dataSource.setPoolName(WRITER_POOL_NAME);
        dataSource.setMaximumPoolSize(1);
        // an in-memory database ends with its connection
        dataSource.setMaxLifetime(isFileDatabase(url) ? DEFAULT_MAX_LIFETIME.toMillis() : 0);
        dataSource.setKeepaliveTime(NO_KEEPALIVE);
        dataSource.setConnectionInitSql(OPTIMIZE_ON_CONNECTION_INIT_SQL);
        return dataSource;
    }

    public static HikariDataSource reader(String url, int poolSize) {
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(url);
        dataSource.setPoolName(READER_POOL_NAME);
        dataSource.setMaximumPoolSize(poolSize);
        dataSource.setMaxLifetime(DEFAULT_MAX_LIFETIME.toMillis());
        dataSource.setKeepaliveTime(NO_KEEPALIVE);
        dataSource.setConnectionInitSql(QUERY_ONLY_ON_CONNECTION_INIT_SQL);
        return dataSource;
    }

    /**
     * Prepares a database file that is still empty: {@code page_size} (from the url) and
     * {@code auto_vacuum=INCREMENTAL} only take effect before the first page is written, and sqlite-jdbc switches to
     * WAL mode (which writes it) before it applies the page size. It knows no url setting for {@code auto_vacuum}.
     */
    public static void initializeNewFile(String url) {
        if (!isFileDatabase(url)) {
            return;
        }
        int query = url.indexOf('?');
        String pageSize = null;
        if (query >= 0) {
            for (String setting : url.substring(query + 1).split("&")) {
                if (setting.toLowerCase(Locale.ROOT).matches("page_size=[0-9]+")) {
                    pageSize = setting.substring(setting.indexOf('=') + 1);
                }
            }
        }
        try (Connection connection = DriverManager.getConnection(query < 0 ? url : url.substring(0, query));
             Statement statement = connection.createStatement()) {
            try (ResultSet pages = statement.executeQuery("PRAGMA page_count")) {
                if (pages.next() && pages.getLong(1) > 0) {
                    return;
                }
            }
            if (pageSize != null) {
                statement.execute("PRAGMA page_size = " + pageSize);
            }
            statement.execute("PRAGMA auto_vacuum = INCREMENTAL");
            // writes the first page
            statement.execute("CREATE TABLE nostr_store_init (x)");
            statement.execute("DROP TABLE nostr_store_init");
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot initialize the sqlite database", e);
        }
    }

    /**
     * Returns whether the url names a database file: in-memory and temporary databases are private to their
     * connection and cannot have separate readers.
     */
    public static boolean isFileDatabase(String url) {
        String name = url.startsWith("jdbc:sqlite:") ? url.substring("jdbc:sqlite:".length()) : "";
        return !name.isEmpty() && !name.startsWith("?") && !name.contains(":memory:") && !name.contains("mode=memory");
    }

    /**
     * In other journal modes, readers and the writer block each other.
     *
     * @throws IllegalStateException if the database is not in WAL mode
     */
    public static void requireWalMode(DataSource dataSource) {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet resultSet = statement.executeQuery("PRAGMA journal_mode")) {
            String journalMode = resultSet.next() ? resultSet.getString(1) : null;
            if (!"wal".equalsIgnoreCase(journalMode)) {
                throw new IllegalStateException("Sqlite file databases must use WAL mode (journal mode is '%s'): add journal_mode=WAL to the url"
                        .formatted(journalMode));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot read the journal mode of the sqlite database", e);
        }
    }
}
