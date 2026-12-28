package org.tbk.nostr.relay.plugin.allowlist.jdbc;

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.SQLException;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AllowlistSchemaTest {

    @Test
    void itShouldNameTheHistoryTableOnFailure() throws SQLException {
        DataSource down = mock(DataSource.class);
        when(down.getConnection()).thenThrow(new SQLException("database is down"));

        IllegalStateException e = assertThrows(IllegalStateException.class, () -> AllowlistSchema.migrate(down, AllowlistSchema.SQLITE));
        assertThat(e.getMessage(), containsString(AllowlistSchema.HISTORY_TABLE));
    }
}
