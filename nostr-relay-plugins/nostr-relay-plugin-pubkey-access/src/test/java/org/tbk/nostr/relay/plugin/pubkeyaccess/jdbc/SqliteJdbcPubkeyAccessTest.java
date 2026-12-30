package org.tbk.nostr.relay.plugin.pubkeyaccess.jdbc;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.io.TempDir;

import javax.sql.DataSource;
import java.nio.file.Path;

class SqliteJdbcPubkeyAccessTest extends AbstractJdbcPubkeyAccessTest {

    @TempDir
    Path directory;

    private HikariDataSource dataSource;

    @Override
    protected DataSource newDatabase() {
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl("jdbc:sqlite:" + directory.resolve("pubkey-access.db"));
        dataSource.setMaximumPoolSize(1);
        return dataSource;
    }

    @AfterEach
    void close() {
        dataSource.close();
    }
}
