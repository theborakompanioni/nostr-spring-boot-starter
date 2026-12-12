package org.tbk.nostr.example.relay.db.migration.sqlite;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.migration.JavaMigration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HexFormat;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.equalToIgnoringCase;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A database created by v0.6.0 (migrations V1 and V2, ids stored as hex text) must be migrated without losing data.
 */
class SqliteMigrationsTest {

    private static final String EVENT_ID = "ab".repeat(32);
    private static final String PUBKEY = "cd".repeat(32);

    @TempDir
    Path tempDir;

    private String url() {
        // foreign keys are enabled, like in the default datasource url (application.yml)
        return "jdbc:sqlite:" + tempDir.resolve("migration-test.db") + "?foreign_keys=true";
    }

    private Flyway flyway(String target, JavaMigration... migrations) {
        return Flyway.configure()
                .dataSource(url(), null, null)
                .locations(new String[0])
                .javaMigrations(migrations)
                .target(target)
                .load();
    }

    @Test
    void itShouldMigrateExistingDataToBinaryIds() throws SQLException {
        flyway("2", new V1__sqlite_init(), new V2__sqlite_nip50_search()).migrate();

        try (Connection connection = DriverManager.getConnection(url())) {
            update(connection, """
                    insert into event (id, pubkey, kind, created_at, content, sig, first_seen_at, deleted_at, expires_at)
                    values (?, ?, 1, 21, 'GM', zeroblob(64), 42, null, 1000)
                    """, EVENT_ID, PUBKEY);
            update(connection, "insert into event_tag (event_id, position, name, value0) values (?, 0, 'p', ?)", EVENT_ID, PUBKEY);
            update(connection, """
                    insert into event_nip50_meta_info (event_id, postgres_ts_config_cfgname, language_iso639_1, searchable_content)
                    values (?, 'english', 'EN', 'good morning')
                    """, EVENT_ID);
        }

        flyway("latest", allMigrations()).migrate();

        try (Connection connection = DriverManager.getConnection(url());
             Statement statement = connection.createStatement()) {
            try (ResultSet event = statement.executeQuery("select * from event")) {
                assertThat(event.next(), is(true));
                assertThat(HexFormat.of().formatHex(event.getBytes("id")), is(EVENT_ID));
                assertThat(HexFormat.of().formatHex(event.getBytes("pubkey")), is(PUBKEY));
                assertThat(event.getString("content"), is("GM"));
                assertThat(event.getLong("expires_at"), is(1000L));
                assertThat(event.getObject("purged_at"), is(nullValue()));
                assertThat(event.next(), is(false));
            }
            try (ResultSet tag = statement.executeQuery("select event_id from event_tag")) {
                assertThat(tag.next(), is(true));
                assertThat(HexFormat.of().formatHex(tag.getBytes("event_id")), is(EVENT_ID));
            }
            // full-text search (NIP-50) is not supported anymore: the fts5 table is dropped including its shadow tables
            try (ResultSet search = statement.executeQuery("select count(*) from sqlite_master where name like 'event_nip50_meta_info%'")) {
                search.next();
                assertThat(search.getLong(1), is(0L));
            }

            // the foreign key references the rebuilt (and renamed) event table
            assertThrows(SQLException.class, () -> statement.execute("insert into event_tag (event_id, position, name) values (zeroblob(32), 0, 'e')"));
            statement.execute("delete from event");
            try (ResultSet count = statement.executeQuery("select count(*) from event_tag")) {
                count.next();
                assertThat(count.getLong(1), is(0L));
            }

            try (ResultSet strict = statement.executeQuery("select count(*) from pragma_table_list where name in ('event', 'event_tag') and strict = 1")) {
                strict.next();
                assertThat(strict.getLong(1), is(2L));
            }
        }
    }

    private static JavaMigration[] allMigrations() {
        return new JavaMigration[]{new V1__sqlite_init(), new V2__sqlite_nip50_search(), new V3__sqlite_binary_ids_and_query_indexes(),
                new V4__sqlite_tag_query_index()};
    }

    @Test
    void itShouldCopyKindAndCreatedAtOfEventsToTheirTags() throws SQLException {
        flyway("3", new V1__sqlite_init(), new V2__sqlite_nip50_search(), new V3__sqlite_binary_ids_and_query_indexes()).migrate();

        try (Connection connection = DriverManager.getConnection(url());
             Statement statement = connection.createStatement()) {
            statement.execute("""
                    insert into event (id, pubkey, kind, created_at, content, sig, first_seen_at)
                    values (unhex('%s'), unhex('%s'), 30023, 21, 'GM', zeroblob(64), 42)""".formatted(EVENT_ID, PUBKEY));
            statement.execute("""
                    insert into event (id, pubkey, kind, created_at, content, sig, first_seen_at)
                    values (unhex('%s'), unhex('%s'), 1, 22, 'GN', zeroblob(64), 43)""".formatted("ef".repeat(32), PUBKEY));
            // tags of any name, also multi-letter ones and tags without a value
            statement.execute("""
                    insert into event_tag (event_id, position, name, value0, value1) values
                    (unhex('%1$s'), 0, 'd', 'article', null),
                    (unhex('%1$s'), 1, 'alt', 'an article', null),
                    (unhex('%1$s'), 2, '-', null, null),
                    (unhex('%2$s'), 0, 'p', '%3$s', 'wss://relay.example')""".formatted(EVENT_ID, "ef".repeat(32), PUBKEY));
        }

        flyway("latest", allMigrations()).migrate();

        try (Connection connection = DriverManager.getConnection(url());
             Statement statement = connection.createStatement()) {
            try (ResultSet tags = statement.executeQuery("""
                    select t.name, t.value0, t.value1, t.kind, t.created_at, e.kind as event_kind, e.created_at as event_created_at
                    from event_tag t join event e on e.id = t.event_id order by t.event_id, t.position""")) {
                int count = 0;
                while (tags.next()) {
                    count++;
                    assertThat(tags.getString("name"), tags.getInt("kind"), is(tags.getInt("event_kind")));
                    assertThat(tags.getString("name"), tags.getLong("created_at"), is(tags.getLong("event_created_at")));
                }
                assertThat(count, is(4));
            }
            try (ResultSet tag = statement.executeQuery("select value0, value1 from event_tag where name = 'p'")) {
                assertThat(tag.next(), is(true));
                assertThat(tag.getString("value0"), is(PUBKEY));
                assertThat(tag.getString("value1"), is("wss://relay.example"));
            }

            // the tag index contains single-letter tags only (NIP-01), ordered like the results (newest first)
            try (ResultSet index = statement.executeQuery("select sql from sqlite_master where type = 'index' and tbl_name = 'event_tag' and sql is not null")) {
                assertThat(index.next(), is(true));
                assertThat(index.getString("sql"), equalToIgnoringCase("create index idx_event_tag_name_value0_created_at"
                                                      + " on event_tag (name, value0, created_at desc, event_id, kind) where length(name) = 1"));
                assertThat("the former tag index is dropped", index.next(), is(false));
            }
        }
    }

    private static void update(Connection connection, String sql, String... parameters) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) {
                statement.setString(i + 1, parameters[i]);
            }
            statement.executeUpdate();
        }
    }
}
