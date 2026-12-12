package org.tbk.nostr.example.relay.db;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;

class SqliteDataSourceConfigTest {

    @Test
    void itShouldUseReaderPoolForFileDatabasesOnly() {
        assertThat(SqliteDataSourceConfig.isFileDatabase("jdbc:sqlite:relay.db?foreign_keys=true&journal_mode=WAL"), is(true));
        assertThat(SqliteDataSourceConfig.isFileDatabase("jdbc:sqlite:/var/lib/relay/relay.db"), is(true));

        // in-memory databases are not shared between connections
        assertThat(SqliteDataSourceConfig.isFileDatabase("jdbc:sqlite::memory:"), is(false));
        assertThat(SqliteDataSourceConfig.isFileDatabase("jdbc:sqlite:"), is(false));
        assertThat(SqliteDataSourceConfig.isFileDatabase("jdbc:sqlite:?foreign_keys=true"), is(false));
        assertThat(SqliteDataSourceConfig.isFileDatabase("jdbc:sqlite:file:test?mode=memory&foreign_keys=true"), is(false));

        assertThat(SqliteDataSourceConfig.isFileDatabase("jdbc:postgresql://localhost:5432/relay"), is(false));
    }

    @TempDir
    Path tempDir;

    private HikariDataSource dataSource(String parameters) {
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl("jdbc:sqlite:" + tempDir.resolve("test.db") + parameters);
        return dataSource;
    }

    // readers and the writer block each other in other journal modes
    @Test
    void itShouldRequireWalMode() {
        try (HikariDataSource dataSource = dataSource("?journal_mode=DELETE")) {
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> SqliteDataSourceConfig.requireWalMode(dataSource));
            assertThat(e.getMessage(), containsString("journal_mode=WAL"));
        }
        try (HikariDataSource dataSource = dataSource("?journal_mode=WAL")) {
            assertDoesNotThrow(() -> SqliteDataSourceConfig.requireWalMode(dataSource));
        }
    }
}
