package org.tbk.nostr.example.relay.db;

import org.junit.jupiter.api.Test;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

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
}
