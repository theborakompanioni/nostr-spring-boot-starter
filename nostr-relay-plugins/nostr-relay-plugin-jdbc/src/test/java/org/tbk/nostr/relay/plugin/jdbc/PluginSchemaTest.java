package org.tbk.nostr.relay.plugin.jdbc;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.sql.DataSource;
import java.sql.SQLException;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Migrations are covered by the tests of plugins with tables.
 */
class PluginSchemaTest {

    @Test
    void itShouldNameTheHistoryTableOnFailure() throws SQLException {
        DataSource down = mock(DataSource.class);
        when(down.getConnection()).thenThrow(new SQLException("database is down"));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> PluginSchema.migrate(down, "my_plugin2", getClass()));
        assertThat(e.getMessage(), containsString("nostr_relay_plugin_my_plugin2_schema_history"));
        assertThat(e.getMessage(), containsString("database is down"));
    }

    @Test
    void itShouldRefuseAnUnsupportedDatabase() throws SQLException {
        DataSource h2 = mock(DataSource.class, RETURNS_DEEP_STUBS);
        when(h2.getConnection().getMetaData().getDatabaseProductName()).thenReturn("H2");

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> PluginSchema.migrate(h2, "test", getClass()));
        assertThat(e.getMessage(), is("Plugins support postgres and sqlite, not: H2"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"a-b", "A", "", "1a"})
    void itShouldRefuseAnInvalidName(String name) {
        DataSource dataSource = mock(DataSource.class);

        assertThrows(IllegalArgumentException.class, () -> PluginSchema.migrate(dataSource, name, getClass()));
    }

    // postgres cuts names after 63 characters: the names of the history's indexes would not differ anymore
    @Test
    void itShouldRefuseANameThatIsTooLongForPostgres() throws SQLException {
        DataSource down = mock(DataSource.class);
        when(down.getConnection()).thenThrow(new SQLException("database is down"));

        assertThrows(IllegalStateException.class, () -> PluginSchema.migrate(down, "a".repeat(23), getClass()));
        assertThrows(IllegalArgumentException.class, () -> PluginSchema.migrate(down, "a".repeat(24), getClass()));
    }
}
