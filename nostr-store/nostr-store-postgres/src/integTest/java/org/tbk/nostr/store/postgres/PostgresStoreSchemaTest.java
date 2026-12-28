package org.tbk.nostr.store.postgres;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.StoreConfig;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;

class PostgresStoreSchemaTest {
    private static final PostgresTestSupport SUPPORT = new PostgresTestSupport();

    private DataSource dataSource;

    @BeforeEach
    void newDatabase() {
        SUPPORT.createDatabase();
        dataSource = SUPPORT.dataSource();
    }

    private long count(String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            return result.next() ? result.getLong(1) : 0;
        }
    }

    private long tables(String name) throws SQLException {
        return count("SELECT count(*) FROM information_schema.tables WHERE table_name = '" + name + "'");
    }

    @Test
    void itShouldCreateTheSchemaAndHistory() throws SQLException {
        PostgresEventStores.migrate(dataSource);

        assertThat(tables("nostr_store_event")).isEqualTo(1);
        assertThat(tables("nostr_store_event_relay")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM nostr_store_schema_history WHERE version = '1' AND success")).isEqualTo(1);
    }

    @Test
    void itShouldDoNothingOnSecondRun() throws SQLException {
        PostgresEventStores.migrate(dataSource);
        PostgresEventStores.migrate(dataSource);

        assertThat(count("SELECT count(*) FROM nostr_store_schema_history WHERE version = '1'")).isEqualTo(1);
    }

    @Test
    void itShouldMigrateNextToOtherTables() throws SQLException {
        SUPPORT.execute("CREATE TABLE something_else (x integer)");

        PostgresEventStores.migrate(dataSource);

        assertThat(tables("nostr_store_event")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM nostr_store_schema_history WHERE version = '1' AND success")).isEqualTo(1);
    }

    @Test
    void itShouldMigrateOnOpen() throws SQLException {
        try (EventStore ignored = SUPPORT.openSameDatabase(StoreConfig.defaults(), PostgresStoreSettings.defaults())) {
            assertThat(count("SELECT count(*) FROM nostr_store_schema_history WHERE version = '1' AND success")).isEqualTo(1);
        }
    }

    @Test
    void itShouldNotTouchTheSchemaIfToldSo() throws SQLException {
        try (EventStore ignored = SUPPORT.openSameDatabase(StoreConfig.builder().initializeSchema(false).build(), PostgresStoreSettings.defaults())) {
            assertThat(count("SELECT count(*) FROM information_schema.tables WHERE table_schema = 'public'")).isZero();
        }
    }
}
