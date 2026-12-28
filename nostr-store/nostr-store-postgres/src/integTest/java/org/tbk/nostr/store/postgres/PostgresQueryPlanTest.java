package org.tbk.nostr.store.postgres;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.TagValue;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.codec.TagKeys;
import org.tbk.nostr.store.internal.Sql;
import org.tbk.nostr.store.spi.RangeQuery.Driver;
import org.tbk.nostr.store.testing.TestEvents;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every statement must be answered from the index it was designed for: no table scan, no bitmap scan, and no sort
 * of more than the newest rows of each range.
 */
class PostgresQueryPlanTest {
    private static final long NOW = 1_700_000_000L;
    private static final PostgresTestSupport SUPPORT = new PostgresTestSupport();

    private static final List<byte[]> AUTHORS = new ArrayList<>();
    private static final List<String> TARGETS = new ArrayList<>();
    private static EventStore store;
    private static Connection connection;

    @BeforeAll
    static void open() throws SQLException {
        store = SUPPORT.open(StoreConfig.builder().clock(() -> NOW).build());
        Random random = new Random(5);
        for (int i = 0; i < 200; i++) {
            AUTHORS.add(TestEvents.bytes(random, 32));
            TARGETS.add(TestEvents.hex(TestEvents.bytes(random, 32)));
        }
        int[] kinds = {1, 1, 1, 6, 7, 7, 1111, 5};
        for (int batch = 0; batch < 30; batch++) {
            List<Event> events = new ArrayList<>();
            for (int i = 0; i < 1_000; i++) {
                List<TagValue> tags = new ArrayList<>();
                tags.add(TestEvents.tag("e", TARGETS.get(random.nextInt(TARGETS.size()))));
                tags.add(TestEvents.tag("p", TestEvents.hex(AUTHORS.get(random.nextInt(AUTHORS.size())))));
                if (random.nextInt(50) == 0) {
                    tags.add(TestEvents.tag("expiration", Long.toString(NOW + 1 + random.nextInt(1_000))));
                }
                events.add(TestEvents.event(AUTHORS.get(random.nextInt(AUTHORS.size())), kinds[random.nextInt(kinds.length)],
                        NOW - random.nextInt(1_000_000), "event", tags));
            }
            store.ingestAll(events);
        }
        connection = SUPPORT.connect();
        try (Statement statement = connection.createStatement()) {
            statement.execute("VACUUM ANALYZE");
        }
    }

    @AfterAll
    static void close() throws SQLException {
        connection.close();
        store.close();
    }

    private static String explain(String sql, Object... parameters) throws SQLException {
        StringBuilder plan = new StringBuilder();
        try (PreparedStatement statement = connection.prepareStatement("EXPLAIN (COSTS OFF) " + sql)) {
            for (int i = 0; i < parameters.length; i++) {
                switch (parameters[i]) {
                    case byte[][] bytes -> statement.setArray(i + 1, connection.createArrayOf("bytea", bytes));
                    case Integer[] ints -> statement.setArray(i + 1, connection.createArrayOf("int4", ints));
                    case Long[] longs -> statement.setArray(i + 1, connection.createArrayOf("int8", longs));
                    case byte[] bytes -> statement.setBytes(i + 1, bytes);
                    default -> statement.setObject(i + 1, parameters[i]);
                }
            }
            try (ResultSet rows = statement.executeQuery()) {
                while (rows.next()) {
                    plan.append(rows.getString(1)).append('\n');
                }
            }
        }
        assertThat(plan.toString()).as(sql).doesNotContain("Seq Scan on nostr_store_event").doesNotContain("Bitmap");
        return plan.toString();
    }

    /**
     * For tables that are empty here: shows that the index can be used.
     */
    private static String explainSmall(String sql, Object... parameters) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET enable_seqscan = off");
            try {
                return explain(sql, parameters);
            } finally {
                statement.execute("RESET enable_seqscan");
            }
        }
    }

    private static byte[][] authors(int count) {
        return AUTHORS.subList(0, count).toArray(byte[][]::new);
    }

    private static byte[][] tagKeys(char letter, int count) {
        byte[][] keys = new byte[count][];
        for (int i = 0; i < count; i++) {
            keys[i] = TagKeys.tagKey(letter, letter == 'e' ? TARGETS.get(i) : TestEvents.hex(AUTHORS.get(i)));
        }
        return keys;
    }

    @Test
    void itShouldReadTheNewestEventsFromTheTimeIndex() throws SQLException {
        String plan = explain(PostgresDialect.selectSql(Driver.TIME, 0, false), 0L, Long.MAX_VALUE, NOW, 100L);
        assertThat(plan).contains("Index Only Scan Backward using nostr_store_event_time on nostr_store_event")
                .contains("Index Scan using nostr_store_event_pkey on nostr_store_event e")
                .doesNotContain("Sort");
    }

    @Test
    void itShouldReadKindRangesFromTheKindIndex() throws SQLException {
        String plan = explain(PostgresDialect.selectSql(Driver.KIND, 0, false), new Integer[]{1, 7}, 0L, Long.MAX_VALUE, NOW, 100L, 100L);
        assertThat(plan).contains("Function Scan on unnest r")
                .contains("Index Only Scan Backward using nostr_store_event_kind on nostr_store_event")
                .contains("Index Scan using nostr_store_event_pkey on nostr_store_event e")
                // only the newest rows of the ranges are sorted
                .contains("Sort Key: nostr_store_event.created_at DESC, nostr_store_event.seq DESC");
    }

    @Test
    void itShouldReadAuthorRangesFromTheAuthorIndex() throws SQLException {
        byte[][] keys = new byte[400][];
        Integer[] kinds = new Integer[400];
        for (int i = 0; i < 400; i++) {
            keys[i] = AUTHORS.get(i / 2);
            kinds[i] = i % 2 == 0 ? 1 : 6;
        }
        String plan = explain(PostgresDialect.selectSql(Driver.AUTHOR, 0, false), keys, kinds, 0L, Long.MAX_VALUE, NOW, 100L, 100L);
        assertThat(plan).contains("Function Scan on r")
                .contains("Index Only Scan Backward using nostr_store_event_author on nostr_store_event")
                .contains("Index Cond: ((pubkey = r.key) AND (kind = r.kind) AND (created_at >= ")
                .contains("Index Scan using nostr_store_event_pkey on nostr_store_event e");
    }

    @Test
    void itShouldReadTagRangesFromTheTagIndex() throws SQLException {
        String plan = explain(PostgresDialect.selectSql(Driver.TAG, 0, false), tagKeys('e', 2), new Integer[]{7, 7}, 0L, Long.MAX_VALUE,
                NOW, 100L, 100L);
        assertThat(plan).contains("Index Only Scan Backward using nostr_store_event_tag_pkey on nostr_store_event_tag t")
                .contains("Index Cond: ((tag_key = r.key) AND (kind = r.kind) AND (created_at >= ")
                .contains("Index Scan using nostr_store_event_pkey on nostr_store_event e");
    }

    @Test
    void itShouldProbeFurtherTagsAndAuthorsPerRow() throws SQLException {
        String plan = explain(PostgresDialect.selectSql(Driver.TAG, 1, true), tagKeys('e', 1), new Integer[]{1}, 0L, Long.MAX_VALUE,
                NOW, tagKeys('p', 3), authors(20), 50L, 50L);
        assertThat(plan).contains("Index Only Scan Backward using nostr_store_event_tag_pkey on nostr_store_event_tag t")
                .contains("Index Only Scan using nostr_store_event_tag_pkey on nostr_store_event_tag o")
                .contains("Index Scan using nostr_store_event_pkey on nostr_store_event a")
                .contains("SubPlan")
                .doesNotContain("Hash");
    }

    @Test
    void itShouldEnumerateKindsBySkippingThroughTheIndex() throws SQLException {
        assertThat(explain(PostgresDialect.enumerateKindsSql(Driver.AUTHOR), (Object) authors(50)))
                .contains("Index Only Scan using nostr_store_event_author on nostr_store_event")
                .contains("Index Cond: (pubkey = r.key)")
                .contains("Recursive Union");
        assertThat(explain(PostgresDialect.enumerateKindsSql(Driver.TAG), (Object) tagKeys('p', 50)))
                .contains("Index Only Scan using nostr_store_event_tag_pkey on nostr_store_event_tag")
                .contains("Index Cond: (tag_key = r.key)");

        // EXPLAIN does not print the subplan of the recursive step: its statement is checked on its own
        assertThat(PostgresDialect.enumerateKindsSql(Driver.AUTHOR))
                .contains("SELECT kind FROM nostr_store_event WHERE pubkey = r.key AND kind > k.kind ORDER BY kind LIMIT 1");
        assertThat(explain("SELECT kind FROM nostr_store_event WHERE pubkey = ? AND kind > ? ORDER BY kind LIMIT 1", AUTHORS.getFirst(), 1))
                .contains("Index Only Scan using nostr_store_event_author on nostr_store_event")
                .contains("AND (kind > 1))")
                .doesNotContain("Sort");
        assertThat(explain("SELECT kind FROM nostr_store_event_tag WHERE tag_key = ? AND kind > ? ORDER BY kind LIMIT 1", tagKeys('p', 1)[0], 1))
                .contains("Index Only Scan using nostr_store_event_tag_pkey on nostr_store_event_tag")
                .contains("AND (kind > 1))")
                .doesNotContain("Sort");
    }

    @Test
    void itShouldCountFromTheIndexes() throws SQLException {
        assertThat(explain(PostgresDialect.countSql(Driver.AUTHOR, 0, false), authors(2), new Integer[]{1, 1}, 0L, Long.MAX_VALUE, NOW))
                .contains("Index Only Scan using nostr_store_event_author on nostr_store_event e");
        assertThat(explain(PostgresDialect.countSql(Driver.TAG, 0, false), tagKeys('e', 2), new Integer[]{7, 7}, 0L, Long.MAX_VALUE, NOW))
                .contains("Index Only Scan using nostr_store_event_tag_pkey on nostr_store_event_tag t");
        assertThat(explain(PostgresDialect.countSql(Driver.KIND, 0, false), new Integer[]{1111}, NOW - 1_000, NOW, NOW))
                .contains("Index Only Scan using nostr_store_event_kind on nostr_store_event e");
        assertThat(explain(PostgresDialect.countSql(Driver.TIME, 0, false), NOW - 1_000, NOW, NOW))
                .contains("Index Only Scan using nostr_store_event_time on nostr_store_event");
    }

    @Test
    void itShouldCheckIngestRulesByKey() throws SQLException {
        byte[] author = AUTHORS.getFirst();
        assertThat(explainSmall(Sql.VANISH_UNTIL, author)).contains("vanish_pkey");
        assertThat(explain(Sql.TOMBSTONE_BY_ID, TagKeys.tagKey('e', TARGETS.getFirst()), author, NOW))
                .contains("using nostr_store_event_tag_pkey on nostr_store_event_tag t")
                .contains("Index Cond: ((tag_key = ").contains("(kind = 5)")
                .contains("Index Scan using nostr_store_event_pkey on nostr_store_event d");
        assertThat(explain(Sql.TOMBSTONE_BY_ADDRESS, TagKeys.tagKey('a', "30023:x:y"), NOW, author, NOW))
                .contains("using nostr_store_event_tag_pkey on nostr_store_event_tag t")
                .contains("(created_at >= ");
        assertThat(explain(Sql.CURRENT_VERSION, author, 0, TagKeys.valueKey(""))).contains("Index Scan using nostr_store_event_addr on nostr_store_event");
        assertThat(explain(Sql.EVENT_BY_ID, author)).contains("Index Scan using nostr_store_event_id on nostr_store_event");
        assertThat(explain(Sql.DELETE_EVENT, 1L)).contains("Index Scan using nostr_store_event_pkey on nostr_store_event");
        assertThat(explain(Sql.DELETE_TAGS_OF_DELETION, 1L))
                .contains("using nostr_store_event_tag_deletion on nostr_store_event_tag")
                .contains("Index Cond: (seq = ");
        assertThat(explain(Sql.DELETE_TAG, TagKeys.tagKey('e', TARGETS.getFirst()), 1, NOW, 1L)).contains("using nostr_store_event_tag_pkey on nostr_store_event_tag");
        assertThat(explainSmall(Sql.RELAY_ID, "wss://relay.example.com")).contains("relay_url_key");
        assertThat(explainSmall(PostgresDialect.DELETE_SEEN_ON, (Object) new Long[]{1L, 2L})).contains("event_relay_pkey");
    }

    @Test
    void itShouldFindWhatMaintenanceDeletesByIndex() throws SQLException {
        assertThat(explain(Sql.EXPIRED, NOW, 1_000)).contains("using nostr_store_event_expiry on nostr_store_event");
        assertThat(explain(Sql.EXPIRED_EXCEPT_DELETIONS, NOW, 1_000)).contains("using nostr_store_event_expiry on nostr_store_event");
        assertThat(explain(Sql.CREATED_BEFORE, NOW - 100_000, 1_000)).contains("Index Scan using nostr_store_event_time on nostr_store_event").doesNotContain("Sort");
        assertThat(explain(Sql.VANISH_AUTHOR_EVENTS, AUTHORS.getFirst(), NOW, 1_000)).contains("using nostr_store_event_author on nostr_store_event");
        assertThat(explain(Sql.VANISH_GIFT_WRAPS, TagKeys.tagKey('p', TestEvents.hex(AUTHORS.getFirst())), NOW, 1_000))
                .contains("using nostr_store_event_tag_pkey on nostr_store_event_tag").contains("(kind = 1059)").contains("(created_at <= ");
        assertThat(explainSmall(Sql.VANISH_PENDING)).contains("vanish_pending");
    }
}
