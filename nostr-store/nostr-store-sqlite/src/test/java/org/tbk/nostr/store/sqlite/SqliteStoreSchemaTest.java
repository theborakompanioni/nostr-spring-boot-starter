package org.tbk.nostr.store.sqlite;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

class SqliteStoreSchemaTest {

    @TempDir
    Path directory;

    private HikariDataSource writer(String name) {
        return SqliteDataSources.writer(SqliteDataSources.defaultUrl(directory.resolve(name).toString()));
    }

    private static long count(HikariDataSource dataSource, String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            return result.next() ? result.getLong(1) : 0;
        }
    }

    private static long tables(HikariDataSource dataSource, String name) throws SQLException {
        return count(dataSource, "SELECT count(*) FROM sqlite_master WHERE type = 'table' AND name = '" + name + "'");
    }

    @Test
    void itShouldCreateTheSchemaAndHistory() throws SQLException {
        try (HikariDataSource writer = writer("create.db")) {
            SqliteEventStores.migrate(writer);

            assertThat(tables(writer, "nostr_store_event")).isEqualTo(1);
            assertThat(tables(writer, "nostr_store_event_relay")).isEqualTo(1);
            assertThat(count(writer, "SELECT count(*) FROM nostr_store_schema_history WHERE version = '1' AND success = 1")).isEqualTo(1);
        }
    }

    @Test
    void itShouldDoNothingOnSecondRun() throws SQLException {
        try (HikariDataSource writer = writer("twice.db")) {
            SqliteEventStores.migrate(writer);
            SqliteEventStores.migrate(writer);

            assertThat(count(writer, "SELECT count(*) FROM nostr_store_schema_history WHERE version = '1'")).isEqualTo(1);
        }
    }

    @Test
    void itShouldMigrateNextToOtherTables() throws SQLException {
        try (HikariDataSource writer = writer("other.db")) {
            try (Connection connection = writer.getConnection(); Statement statement = connection.createStatement()) {
                statement.execute("CREATE TABLE something_else (x integer)");
            }

            SqliteEventStores.migrate(writer);

            assertThat(tables(writer, "nostr_store_event")).isEqualTo(1);
            assertThat(count(writer, "SELECT count(*) FROM nostr_store_schema_history WHERE version = '1' AND success = 1")).isEqualTo(1);
        }
    }
}
