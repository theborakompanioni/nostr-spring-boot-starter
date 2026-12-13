package org.tbk.nostr.store.sqlite;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.internal.Sql;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every statement must be answered from the index it was designed for: no table scan, no sort.
 */
class SqliteQueryPlanTest {
    private static final SqliteTestSupport SUPPORT = new SqliteTestSupport();
    private static EventStore store;
    private static Connection connection;

    @BeforeAll
    static void open() throws SQLException {
        store = SUPPORT.open(StoreConfig.builder().clientMode(true).build());
        connection = DriverManager.getConnection(SUPPORT.url());
    }

    @AfterAll
    static void close() throws SQLException {
        connection.close();
        store.close();
    }

    private static List<String> plan(String sql) throws SQLException {
        List<String> plan = new ArrayList<>();
        try (Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery("EXPLAIN QUERY PLAN " + sql)) {
            while (rows.next()) {
                plan.add(rows.getString("detail"));
            }
        }
        return plan;
    }

    private static void assertPlan(String sql, String... steps) throws SQLException {
        List<String> plan = plan(sql);
        assertThat(plan).as(sql).containsExactly(steps);
    }

    @Test
    void itShouldReadRangesInIndexOrder() throws SQLException {
        assertPlan(SqliteDialect.RANGE_AUTHOR + SqliteDialect.LIMIT,
                "SEARCH event USING COVERING INDEX event_author (pubkey=? AND kind=? AND created_at>? AND created_at<?)");
        assertPlan(SqliteDialect.RANGE_KIND + SqliteDialect.LIMIT,
                "SEARCH event USING COVERING INDEX event_kind (kind=? AND created_at>? AND created_at<?)");
        assertPlan(SqliteDialect.RANGE_TIME + SqliteDialect.LIMIT,
                "SEARCH event USING COVERING INDEX event_time (created_at>? AND created_at<?)");
        assertPlan(SqliteDialect.RANGE_TAG + SqliteDialect.LIMIT,
                "SEARCH event_tag USING PRIMARY KEY (tag_key=? AND kind=? AND created_at>? AND created_at<?)");
    }

    @Test
    void itShouldCountFromTheIndex() throws SQLException {
        assertPlan(SqliteDialect.COUNT_AUTHOR,
                "SEARCH event USING COVERING INDEX event_author (pubkey=? AND kind=? AND created_at>? AND created_at<?)");
        assertPlan(SqliteDialect.COUNT_KIND, "SEARCH event USING COVERING INDEX event_kind (kind=? AND created_at>? AND created_at<?)");
        assertPlan(SqliteDialect.COUNT_TIME, "SEARCH event USING COVERING INDEX event_time (created_at>? AND created_at<?)");
        assertPlan(SqliteDialect.COUNT_TAG, "SEARCH event_tag USING PRIMARY KEY (tag_key=? AND kind=? AND created_at>? AND created_at<?)");
    }

    @Test
    void itShouldEnumerateKindsBySkippingThroughTheIndex() throws SQLException {
        assertPlan(SqliteDialect.NEXT_KIND_AUTHOR, "SEARCH event USING COVERING INDEX event_author (pubkey=? AND kind>?)");
        assertPlan(SqliteDialect.NEXT_KIND_TAG, "SEARCH event_tag USING PRIMARY KEY (tag_key=? AND kind>?)");
    }

    @Test
    void itShouldProbeAndFetchByKey() throws SQLException {
        assertPlan(SqliteDialect.TAG_EXISTS, "SEARCH event_tag USING PRIMARY KEY (tag_key=? AND kind=? AND created_at=? AND seq=?)");
        assertPlan(SqliteDialect.PUBKEY_BY_SEQ, "SEARCH event USING INTEGER PRIMARY KEY (rowid=?)");
        assertPlan(SqliteDialect.EVENT_BY_SEQ, "SEARCH event USING INTEGER PRIMARY KEY (rowid=?)");
        assertPlan(SqliteDialect.EVENT_BY_ID, "SEARCH event USING INDEX event_id (id=?)");
        assertPlan(SqliteDialect.DELETE_TAG, "SEARCH event_tag USING PRIMARY KEY (tag_key=? AND kind=? AND created_at=? AND seq=?)");
    }

    @Test
    void itShouldCheckIngestRulesByKey() throws SQLException {
        assertPlan(Sql.VANISH_UNTIL, "SEARCH vanish USING PRIMARY KEY (pubkey=?)");
        assertPlan(Sql.TOMBSTONE_BY_ID,
                "SEARCH t USING PRIMARY KEY (tag_key=? AND kind=?)",
                "SEARCH d USING INTEGER PRIMARY KEY (rowid=?)");
        assertPlan(Sql.TOMBSTONE_BY_ADDRESS,
                "SEARCH t USING PRIMARY KEY (tag_key=? AND kind=? AND created_at>?)",
                "SEARCH d USING INTEGER PRIMARY KEY (rowid=?)");
        assertPlan(Sql.CURRENT_VERSION, "SEARCH event USING INDEX event_addr (pubkey=? AND kind=? AND d_key=?)");
        assertPlan(Sql.EVENT_REF_BY_ID, "SEARCH event USING INDEX event_id (id=?)");
        assertPlan(Sql.DELETE_EVENT, "SEARCH event USING INTEGER PRIMARY KEY (rowid=?)");
        assertPlan(Sql.RELAY_ID, "SEARCH relay USING COVERING INDEX sqlite_autoindex_relay_1 (url=?)");
        assertPlan(Sql.EVENT_RELAY_DELETE, "SEARCH event_relay USING PRIMARY KEY (seq=?)");
    }

    @Test
    void itShouldFindWhatMaintenanceDeletesByIndex() throws SQLException {
        assertPlan(Sql.EXPIRED, "SEARCH event USING COVERING INDEX event_expiry (expires_at<?)");
        assertPlan(Sql.EXPIRED_EXCEPT_DELETIONS, "SEARCH event USING INDEX event_expiry (expires_at<?)");
        assertPlan(Sql.CREATED_BEFORE, "SEARCH event USING INDEX event_time (created_at<?)");
        assertPlan(Sql.VANISH_AUTHOR_EVENTS, "SEARCH event USING COVERING INDEX event_author (pubkey=?)");
        assertPlan(Sql.VANISH_GIFT_WRAPS, "SEARCH event_tag USING PRIMARY KEY (tag_key=? AND kind=? AND created_at<?)");
        assertPlan(Sql.VANISH_PENDING, "SCAN vanish USING COVERING INDEX vanish_pending");
    }
}
