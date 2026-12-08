package org.tbk.nostr.example.relay.db.migration.postgres;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles({"test"})
class PostgresMigrationsTest {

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
                "idx_event_tag_name_md5_value0",
                "idx_event_created_at_id",
                "idx_event_kind_created_at_id",
                "idx_event_pubkey_kind_created_at_id",
                "idx_event_deleted_at",
                "idx_event_expires_at"
        ).forEach(indexName -> assertThat(indexName, isValid(indexName), is(true)));

        assertThat("single letter tag indexes are dropped", isValid("idx_event_tag_lower_e"), is(nullValue()));
        assertThat("single letter tag indexes are dropped", isValid("idx_event_tag_upper_Z"), is(nullValue()));
        assertThat("feed indexes without tie order are dropped", isValid("idx_event_created_at"), is(nullValue()));
        assertThat("feed indexes without tie order are dropped", isValid("idx_event_kind_created_at"), is(nullValue()));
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
        assertThat(versions, hasItems("3", "5"));
    }

    /**
     * A failed concurrent index build leaves an invalid index behind - it must be replaced when run again.
     */
    @Test
    void itShouldReplaceInvalidIndexLeftOverFromFailedConcurrentBuild() throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(true);
            try (Statement statement = connection.createStatement()) {
                statement.execute("drop table if exists concurrent_index_test");
                statement.execute("create table concurrent_index_test (value integer)");
                statement.execute("insert into concurrent_index_test values (1), (1)");
            }
            // fails due to duplicate values, leaving an invalid index behind
            assertThrows(SQLException.class, () -> {
                try (Statement statement = connection.createStatement()) {
                    statement.execute("create unique index concurrently idx_concurrent_index_test ON concurrent_index_test (value)");
                }
            });
            assertThat(ConcurrentIndexes.isInvalid(connection, "idx_concurrent_index_test"), is(true));

            ConcurrentIndexes.create(connection, "idx_concurrent_index_test", "ON concurrent_index_test (value)");

            assertThat(ConcurrentIndexes.isInvalid(connection, "idx_concurrent_index_test"), is(false));
            assertThat(isValid("idx_concurrent_index_test"), is(true));
        } finally {
            jdbcTemplate.execute("drop table if exists concurrent_index_test");
        }
    }

    @Test
    void itShouldRejectInvalidIndexNames() throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            assertThrows(IllegalArgumentException.class, () -> ConcurrentIndexes.drop(connection, "idx; drop table event"));
        }
    }
}
