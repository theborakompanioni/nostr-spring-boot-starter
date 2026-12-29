package org.tbk.nostr.relay.plugin.allowlist.jdbc;

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AllowlistSchemaTest {

    @Test
    void itShouldNameTheHistoryTableOnFailure() throws SQLException {
        DataSource down = mock(DataSource.class);
        when(down.getConnection()).thenThrow(new SQLException("database is down"));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> AllowlistSchema.migrate(down));
        assertThat(e.getMessage(), containsString(AllowlistSchema.HISTORY_TABLE));
    }

    @Test
    void itShouldRefuseAnUnsupportedDatabase() throws SQLException {
        DataSource h2 = mock(DataSource.class, RETURNS_DEEP_STUBS);
        when(h2.getConnection().getMetaData().getDatabaseProductName()).thenReturn("H2");

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> AllowlistSchema.migrate(h2));
        assertThat(e.getMessage(), is("The allowlist supports postgres and sqlite, not: H2"));
    }
}
