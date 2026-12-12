package org.tbk.nostr.example.relay.db.migration.postgres;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.migration.JavaMigration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"test"})
class PostgresMigrationsTest {

    private static final String EVENT_ID = "ab".repeat(32);
    private static final String PUBKEY = "cd".repeat(32);

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private Boolean isValid(String indexName) {
        List<Boolean> result = jdbcTemplate.queryForList(
                "select i.indisvalid from pg_index i where i.indexrelid = to_regclass(?)", Boolean.class, indexName);
        return result.isEmpty() ? null : result.getFirst();
    }

    @Test
    void itShouldCreateValidIndexes() {
        List.of(
                "idx_event_tag_name_value0_prefix_created_at",
                "idx_event_created_at_id",
                "idx_event_kind_created_at_id",
                "idx_event_pubkey_kind_created_at_id",
                "idx_event_deleted_at",
                "idx_event_expires_at"
        ).forEach(indexName -> assertThat(indexName, isValid(indexName), is(true)));

        assertThat("single letter tag indexes are dropped", isValid("idx_event_tag_lower_e"), is(nullValue()));
        assertThat("single letter tag indexes are dropped", isValid("idx_event_tag_upper_z"), is(nullValue()));
        assertThat("feed indexes without tie order are dropped", isValid("idx_event_pubkey_kind_created_at"), is(nullValue()));
        assertThat("the former tag index is dropped", isValid("idx_event_tag_name_value0_prefix"), is(nullValue()));

        // the tag index contains single-letter tags only (NIP-01), ordered like the results (newest first)
        assertThat(jdbcTemplate.queryForObject("select pg_get_indexdef(to_regclass('idx_event_tag_name_value0_prefix_created_at'))", String.class),
                endsWith("USING btree (name, substr(value0, 1, 256), created_at DESC, event_id) INCLUDE (kind) WHERE (length(name) = 1)"));
    }

    @Test
    void itShouldStoreIdsAsBytes() {
        List<Map<String, Object>> columns = jdbcTemplate.queryForList("""
                select table_name, column_name, data_type from information_schema.columns
                where table_schema = current_schema() and (column_name in ('id', 'pubkey', 'event_id'))
                and table_name in ('event', 'event_tag')
                """);
        assertThat(columns, hasSize(3));
        columns.forEach(it -> assertThat(it.toString(), it.get("data_type"), is("bytea")));
    }

    @Test
    void itShouldUsePartialIndexesToFindPurgeableEvents() {
        for (String column : List.of("deleted_at", "expires_at")) {
            // on a single connection: disable sequential scans, which would be cheaper on (almost) empty tables
            String plan = jdbcTemplate.execute((ConnectionCallback<String>) connection -> {
                try (Statement statement = connection.createStatement()) {
                    // generic plan of a prepared statement, like the queries issued by hibernate (bound parameters)
                    statement.execute("set enable_seqscan = off");
                    statement.execute("set plan_cache_mode = force_generic_plan");
                    statement.execute("prepare purge_query(bigint, integer, integer) as select e.id from event e where e.%s < $1 and e.purged_at is null and e.kind <> $2 limit $3".formatted(column));
                    StringBuilder result = new StringBuilder();
                    try (ResultSet resultSet = statement.executeQuery("explain execute purge_query(null, null, null)")) {
                        while (resultSet.next()) {
                            result.append(resultSet.getString(1)).append('\n');
                        }
                    } finally {
                        statement.execute("deallocate all");
                        statement.execute("reset all");
                    }
                    return result.toString();
                }
            });
            assertThat(plan, containsString("idx_event_%s".formatted(column)));
        }
    }

    @Test
    void itShouldApplyAllMigrationsSuccessfully() {
        List<String> failed = jdbcTemplate.queryForList(
                "select version from flyway_schema_history where success = false", String.class);
        assertThat(failed, is(empty()));

        List<String> versions = jdbcTemplate.queryForList(
                "select version from flyway_schema_history where version is not null order by installed_rank", String.class);
        assertThat(versions, contains("1", "2", "3", "4"));
    }

    /**
     * A database created by v0.6.0 (migrations V1 and V2, ids stored as hex text) must be migrated without losing data.
     */
    @Test
    void itShouldMigrateExistingDataToBinaryIds() {
        String schema = "migration_test_" + System.nanoTime();
        try {
            flyway(schema, "2", new V1__postgresql_init(), new V2__postgresql_nip50_search()).migrate();

            // on a single connection using the test schema: the trigger function of V2 references its table unqualified
            jdbcTemplate.execute((ConnectionCallback<Void>) connection -> {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("set search_path to " + schema);
                    try {
                        JdbcTemplate template = new JdbcTemplate(new SingleConnectionDataSource(connection, true));
                        template.update("""
                                insert into event (id, pubkey, kind, created_at, content, sig, first_seen_at, deleted_at, expires_at)
                                values (?, ?, 1, 21, 'GM', ?, 42, null, 1000)
                                """, EVENT_ID, PUBKEY, new byte[64]);
                        template.update("insert into event_tag (event_id, position, name, value0) values (?, 0, 'p', ?)", EVENT_ID, PUBKEY);
                        template.update("""
                                insert into event_nip50_meta_info (event_id, language_iso639_1, postgres_ts_config_cfgname, searchable_content)
                                values (?, 'EN', 'english', 'GM')
                                """, EVENT_ID);
                    } finally {
                        statement.execute("reset search_path");
                    }
                }
                return null;
            });
            JdbcTemplate template = jdbcTemplate;

            flyway(schema, "latest", new V1__postgresql_init(), new V2__postgresql_nip50_search(), new V3__postgresql_binary_ids_and_query_indexes(),
                    new V4__postgresql_tag_query_index()).migrate();

            Map<String, Object> event = template.queryForMap("select * from %s.event".formatted(schema));
            assertThat(HexFormat.of().formatHex((byte[]) event.get("id")), is(EVENT_ID));
            assertThat(HexFormat.of().formatHex((byte[]) event.get("pubkey")), is(PUBKEY));
            assertThat(event.get("content"), is("GM"));
            assertThat(event.get("expires_at"), is(1000L));
            assertThat(event.get("purged_at"), is(nullValue()));

            Map<String, Object> tag = template.queryForMap("select * from %s.event_tag where value0 = ?".formatted(schema), PUBKEY);
            assertThat(HexFormat.of().formatHex((byte[]) tag.get("event_id")), is(EVENT_ID));
            // kind and created_at of the event are copied to its tags
            assertThat(tag.get("kind"), is(1));
            assertThat(tag.get("created_at"), is(21L));

            // full-text search (NIP-50) is not supported anymore
            assertThat(template.queryForObject("select to_regclass(?)::text", String.class, schema + ".event_nip50_meta_info"), is(nullValue()));
            assertThat(template.queryForObject("select count(*) from pg_proc p join pg_namespace n on n.oid = p.pronamespace where n.nspname = ? and p.proname = 'update_event_nip50_meta_info_tsvector'", Long.class, schema), is(0L));

            // foreign keys have been restored
            template.update("delete from %s.event".formatted(schema));
            assertThat(template.queryForObject("select count(*) from %s.event_tag".formatted(schema), Long.class), is(0L));
        } finally {
            jdbcTemplate.execute("drop schema if exists %s cascade".formatted(schema));
        }
    }

    private Flyway flyway(String schema, String target, JavaMigration... migrations) {
        return Flyway.configure()
                .dataSource(dataSource)
                .schemas(schema)
                .locations(new String[0])
                .javaMigrations(migrations)
                .target(target)
                .load();
    }
}
