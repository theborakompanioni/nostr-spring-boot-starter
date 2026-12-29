package org.tbk.nostr.relay.plugin.allowlist.jdbc;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;

import javax.sql.DataSource;
import java.nio.file.Path;

class SqliteJdbcAllowlistTest extends AbstractJdbcAllowlistTest {

    @TempDir
    Path directory;

    private HikariDataSource dataSource;

    @Override
    protected DataSource newDatabase() {
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl("jdbc:sqlite:" + directory.resolve("allowlist.db"));
        dataSource.setMaximumPoolSize(1);
        return dataSource;
    }

    @Override
    protected String migrations() {
        return AllowlistSchema.SQLITE;
    }

    @AfterEach
    void close() {
        dataSource.close();
    }
}
