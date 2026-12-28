package org.tbk.nostr.store.postgres;

import org.tbk.nostr.store.StoredEvent;
import org.tbk.nostr.store.internal.Rows;
import org.tbk.nostr.store.internal.Sql;
import org.tbk.nostr.store.spi.Range;
import org.tbk.nostr.store.spi.RangeQuery;
import org.tbk.nostr.store.spi.RangeQuery.Driver;
import org.tbk.nostr.store.spi.StoreConnection;
import org.tbk.nostr.store.spi.StoreDialect;
import org.tbk.nostr.store.spi.StoreStatement;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * Postgres answers a set of ranges with one statement: a lateral subquery per range, a top-N sort over their
 * results, then the rows of the remaining events.
 */
public final class PostgresDialect implements StoreDialect {
    public static final String CHANNEL = "nostr_event";


    private static final String KEY_KIND_RANGES = "unnest(?::bytea[], ?::int[]) AS r(key, kind)";
    private static final String KIND_RANGES = "unnest(?::int[]) AS r(kind)";

    private static final String ORDER = " ORDER BY created_at DESC, seq DESC";

    // expires_at is part of every index read here: expired events are skipped before a limit applies
    private static final String BOUNDS = bounds("");

    // a scalar subquery with LIMIT 1 is evaluated per row and stops at the limit (EXISTS becomes a hash join)
    private static final String TAG_PROBE = " " + """
            AND (SELECT true FROM nostr_store_event_tag o
                  WHERE o.tag_key = ANY(?::bytea[]) AND o.kind = t.kind AND o.created_at = t.created_at AND o.seq = t.seq
                  LIMIT 1)""";

    private static final String AUTHOR_PROBE = " AND (SELECT true FROM nostr_store_event a WHERE a.seq = t.seq AND a.pubkey = ANY(?::bytea[]))";

    private static final String INSERT_TAGS = "INSERT INTO nostr_store_event_tag (tag_key, kind, created_at, seq, expires_at) SELECT k, ?, ?, ?, ?::bigint FROM unnest(?::bytea[]) AS k";
    private static final String DELETE_TAGS = "DELETE FROM nostr_store_event_tag WHERE tag_key = ANY(?::bytea[]) AND kind = ? AND created_at = ? AND seq = ?";

    static final String DELETE_SEEN_ON = "DELETE FROM nostr_store_event_relay WHERE seq = ANY(?::bigint[])";

    private static final String SELECT_BY_IDS = "SELECT " + Sql.EVENT_COLUMNS + " FROM nostr_store_event WHERE id = ANY(?::bytea[])";

    private static final String LOCK = "SELECT pg_advisory_xact_lock(?)";


    @Override
    public void lockAuthors(StoreConnection c, List<byte[]> pubkeys) {
        // always in the same order, so that batches cannot deadlock
        TreeSet<Long> keys = new TreeSet<>();
        pubkeys.forEach(it -> keys.add(lockKey(it)));
        StoreStatement lock = c.prepare(LOCK);
        for (long key : keys) {
            lock.bindLong(1, key);
            try {
                lock.step();
            } finally {
                lock.reset();
            }
        }
    }

    /**
     * The first 8 bytes of the pubkey. Authors sharing them only wait for each other.
     */
    static long lockKey(byte[] pubkey) {
        return ByteBuffer.wrap(pubkey).getLong();
    }

    // --- queries

    private static String bounds(String alias) {
        return "%1$screated_at BETWEEN ? AND ? AND (%1$sexpires_at IS NULL OR %1$sexpires_at > ?)".formatted(alias);
    }

    /**
     * The statement returning the newest entries of the ranges. One text per driver and number of probes,
     * whatever the sizes of the lists.
     */
    static String topSql(Driver driver, int tagProbes, boolean authors) {
        return switch (driver) {
            case TIME -> "SELECT created_at, seq FROM nostr_store_event WHERE " + BOUNDS + ORDER + " LIMIT ?";
            case KIND -> top(false, KIND_RANGES,
                    "SELECT created_at, seq FROM nostr_store_event WHERE kind = r.kind AND " + BOUNDS + ORDER + " LIMIT ?");
            case AUTHOR -> top(false, KEY_KIND_RANGES,
                    "SELECT created_at, seq FROM nostr_store_event WHERE pubkey = r.key AND kind = r.kind AND " + BOUNDS + ORDER + " LIMIT ?");
            // DISTINCT: an event carrying several of the requested values appears once per value
            case TAG -> top(true, KEY_KIND_RANGES,
                    "SELECT t.created_at, t.seq FROM nostr_store_event_tag t WHERE t.tag_key = r.key AND t.kind = r.kind AND " + bounds("t.")
                    + TAG_PROBE.repeat(tagProbes) + (authors ? AUTHOR_PROBE : "")
                    + " ORDER BY t.created_at DESC, t.seq DESC LIMIT ?");
        };
    }

    private static String top(boolean distinct, String ranges, String range) {
        return "SELECT " + (distinct ? "DISTINCT " : "") + "x.created_at, x.seq FROM " + ranges
               + " CROSS JOIN LATERAL (" + range + ") x ORDER BY x.created_at DESC, x.seq DESC LIMIT ?";
    }

    static String selectSql(Driver driver, int tagProbes, boolean authors) {
        return "SELECT e.seq, e.id, e.pubkey, e.created_at, e.kind, e.tags, e.content, e.sig, e.expires_at FROM ("
               + topSql(driver, tagProbes, authors)
               + ") top JOIN nostr_store_event e USING (seq) ORDER BY top.created_at DESC, top.seq DESC";
    }

    static String countSql(Driver driver, int tagProbes, boolean authors) {
        return switch (driver) {
            case TIME -> "SELECT count(*) FROM nostr_store_event WHERE " + BOUNDS;
            case KIND -> "SELECT count(*) FROM " + KIND_RANGES
                         + " JOIN nostr_store_event e ON e.kind = r.kind AND " + bounds("e.");
            case AUTHOR -> "SELECT count(*) FROM " + KEY_KIND_RANGES
                           + " JOIN nostr_store_event e ON e.pubkey = r.key AND e.kind = r.kind AND " + bounds("e.");
            case TAG -> "SELECT count(*) FROM " + KEY_KIND_RANGES
                        + " JOIN nostr_store_event_tag t ON t.tag_key = r.key AND t.kind = r.kind AND " + bounds("t.")
                        + TAG_PROBE.repeat(tagProbes) + (authors ? AUTHOR_PROBE : "");
        };
    }

    static String enumerateKindsSql(Driver driver) {
        String table = driver == Driver.AUTHOR ? "nostr_store_event" : "nostr_store_event_tag";
        String column = driver == Driver.AUTHOR ? "pubkey" : "tag_key";
        // a loose index scan: one index probe per distinct kind
        return """
                SELECT r.key, k.kind FROM unnest(?::bytea[]) AS r(key)
                CROSS JOIN LATERAL (
                    WITH RECURSIVE k(kind) AS (
                        (SELECT kind FROM %1$s WHERE %2$s = r.key ORDER BY kind LIMIT 1)
                        UNION ALL
                        SELECT (SELECT kind FROM %1$s WHERE %2$s = r.key AND kind > k.kind ORDER BY kind LIMIT 1)
                        FROM k WHERE k.kind IS NOT NULL
                    )
                    SELECT kind FROM k WHERE kind IS NOT NULL
                ) k""".formatted(table, column);
    }

    @Override
    public List<StoredEvent> selectRanges(StoreConnection c, RangeQuery q) {
        StoreStatement select = c.prepare(selectSql(q.driver(), q.tagProbes().size(), q.authors() != null));
        int index = bindRanges(select, q);
        if (q.driver() != Driver.TIME) {
            // of every range, then of all of them
            select.bindLong(index++, q.limit());
        }
        select.bindLong(index, q.limit());

        List<StoredEvent> events = new ArrayList<>();
        try {
            while (select.step()) {
                events.add(Rows.event(select));
            }
        } finally {
            select.reset();
        }
        return events;
    }

    @Override
    public long countRanges(StoreConnection c, RangeQuery q) {
        StoreStatement select = c.prepare(countSql(q.driver(), q.tagProbes().size(), q.authors() != null));
        bindRanges(select, q);
        try {
            return select.step() ? select.getLong(1) : 0;
        } finally {
            select.reset();
        }
    }

    /**
     * Binds the ranges, the time bounds, the time of the query and the probes.
     *
     * @return the index of the next parameter
     */
    private static int bindRanges(StoreStatement statement, RangeQuery q) {
        int index = 1;
        if (q.driver() == Driver.AUTHOR || q.driver() == Driver.TAG) {
            List<byte[]> keys = new ArrayList<>(q.ranges().size());
            q.ranges().forEach(it -> keys.add(it.key()));
            statement.bindBytesArray(index++, keys);
        }
        if (q.driver() != Driver.TIME) {
            long[] kinds = new long[q.ranges().size()];
            for (int i = 0; i < kinds.length; i++) {
                kinds[i] = q.ranges().get(i).kind();
            }
            statement.bindLongArray(index++, kinds);
        }
        statement.bindLong(index++, q.since()).bindLong(index++, q.until()).bindLong(index++, q.now());
        for (List<byte[]> probe : q.tagProbes()) {
            statement.bindBytesArray(index++, probe);
        }
        if (q.authors() != null) {
            statement.bindBytesArray(index++, q.authors());
        }
        return index;
    }

    @Override
    public List<StoredEvent> selectByIds(StoreConnection c, List<byte[]> ids) {
        StoreStatement select = c.prepare(SELECT_BY_IDS).bindBytesArray(1, ids);
        List<StoredEvent> events = new ArrayList<>(ids.size());
        try {
            while (select.step()) {
                events.add(Rows.event(select));
            }
        } finally {
            select.reset();
        }
        return events;
    }

    @Override
    public List<Range> enumerateKinds(StoreConnection c, Driver driver, List<byte[]> keys, long deadlineNanos) {
        // the statement has a timeout
        StoreStatement select = c.prepare(enumerateKindsSql(driver)).bindBytesArray(1, keys);
        List<Range> ranges = new ArrayList<>();
        try {
            while (select.step()) {
                ranges.add(new Range(select.getBytes(1), (int) select.getLong(2)));
            }
        } finally {
            select.reset();
        }
        return ranges;
    }

    // --- writes

    @Override
    public void insertTags(StoreConnection c, List<byte[]> tagKeys, int kind, long createdAt, long seq, Long expiresAt) {
        if (tagKeys.isEmpty()) {
            return;
        }
        StoreStatement insert = c.prepare(INSERT_TAGS).bindLong(1, kind).bindLong(2, createdAt).bindLong(3, seq);
        if (expiresAt == null) {
            insert.bindNull(4);
        } else {
            insert.bindLong(4, expiresAt);
        }
        insert.bindBytesArray(5, tagKeys);
        try {
            insert.execute();
        } finally {
            insert.reset();
        }
    }

    @Override
    public void deleteSeenOn(StoreConnection c, long[] seqs) {
        if (seqs.length == 0) {
            return;
        }
        // one statement for all events: a statement per event costs a round trip each
        StoreStatement delete = c.prepare(DELETE_SEEN_ON).bindLongArray(1, seqs);
        try {
            delete.execute();
        } finally {
            delete.reset();
        }
    }

    @Override
    public void deleteTags(StoreConnection c, List<byte[]> tagKeys, int kind, long createdAt, long seq) {
        if (tagKeys.isEmpty()) {
            return;
        }
        StoreStatement delete = c.prepare(DELETE_TAGS).bindBytesArray(1, tagKeys).bindLong(2, kind).bindLong(3, createdAt).bindLong(4, seq);
        try {
            delete.execute();
        } finally {
            delete.reset();
        }
    }
}
