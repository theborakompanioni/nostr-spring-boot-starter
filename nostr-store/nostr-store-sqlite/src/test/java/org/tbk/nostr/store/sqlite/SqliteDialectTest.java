package org.tbk.nostr.store.sqlite;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.QueryTimeoutException;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.codec.TagKeys;
import org.tbk.nostr.store.jdbc.JdbcStoreConnection;
import org.tbk.nostr.store.spi.Range;
import org.tbk.nostr.store.spi.RangeQuery;
import org.tbk.nostr.store.spi.RangeQuery.Driver;
import org.tbk.nostr.store.spi.StoreConnection;
import org.tbk.nostr.store.testing.TestEvents;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SqliteDialectTest {
    private static final SqliteTestSupport SUPPORT = new SqliteTestSupport();

    @Test
    void itShouldStopListingKindsAtTheDeadline() throws SQLException {
        EventStore store = SUPPORT.open(StoreConfig.defaults());
        try (Connection connection = DriverManager.getConnection(SUPPORT.url())) {
            StoreConnection c = new JdbcStoreConnection(connection, 0);
            SqliteDialect dialect = new SqliteDialect();
            // the deadline is not checked on every probe
            List<byte[]> keys = new ArrayList<>();
            for (int i = 0; i < 100; i++) {
                keys.add(new byte[]{(byte) i});
            }

            assertThat(dialect.enumerateKinds(c, Driver.AUTHOR, keys, Long.MAX_VALUE)).isEmpty();
            assertThatThrownBy(() -> dialect.enumerateKinds(c, Driver.TAG, keys, System.nanoTime() - 1))
                    .isInstanceOf(QueryTimeoutException.class);
        } finally {
            store.close();
        }
    }

    @Test
    void itShouldStopReadingRangesAtTheDeadline() throws SQLException {
        EventStore store = SUPPORT.open(StoreConfig.defaults());
        try (Connection connection = DriverManager.getConnection(SUPPORT.url())) {
            byte[] author = TestEvents.pubkey();
            List<Event> events = new ArrayList<>();
            for (int i = 0; i < 100; i++) {
                events.add(TestEvents.event(author, 1, 1_000 + i, "note " + i, TestEvents.tag("t", "x")));
            }
            store.ingestAll(events);
            StoreConnection c = new JdbcStoreConnection(connection, 0);
            SqliteDialect dialect = new SqliteDialect();
            List<Range> ranges = List.of(new Range(TagKeys.tagKey('t', "x"), 1));

            for (List<byte[]> authors : Arrays.asList(null, List.of(author))) {
                // with authors, every row is checked: the deadline is looked at once in a while
                RangeQuery inTime = new RangeQuery(Driver.TAG, ranges, 0, Long.MAX_VALUE, 1_000, List.of(), authors, 2_000, Long.MAX_VALUE);
                RangeQuery late = new RangeQuery(Driver.TAG, ranges, 0, Long.MAX_VALUE, 1_000, List.of(), authors, 2_000, System.nanoTime() - 1);

                assertThat(dialect.selectRanges(c, inTime)).hasSize(100);
                assertThat(dialect.countRanges(c, inTime)).isEqualTo(100);
                assertThatThrownBy(() -> dialect.selectRanges(c, late)).isInstanceOf(QueryTimeoutException.class);
                assertThatThrownBy(() -> dialect.countRanges(c, late)).isInstanceOf(QueryTimeoutException.class);
            }
        } finally {
            store.close();
        }
    }
}
