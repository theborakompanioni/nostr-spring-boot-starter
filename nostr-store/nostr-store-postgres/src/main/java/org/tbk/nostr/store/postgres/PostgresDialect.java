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
import java.util.function.BiConsumer;

/**
 * Postgres answers a set of ranges with one statement: a lateral subquery per range, a top-N sort over their
 * results, then the rows of the remaining events.
 */
public final class PostgresDialect implements StoreDialect {
    public static final String CHANNEL = "nostr_event";

    // a notification payload must be shorter than 8000 bytes
    private static final int MAX_PAYLOAD_LENGTH = 7_900;

    private static final String KEY_KIND_RANGES = "unnest(?::bytea[], ?::int[]) AS r(key, kind)";
    private static final String KIND_RANGES = "unnest(?::int[]) AS r(kind)";

    private static final String ORDER = " ORDER BY created_at DESC, seq DESC";

    // a scalar subquery with LIMIT 1 is evaluated per row and stops at the limit (EXISTS becomes a hash join)
    private static final String TAG_PROBE = " " + """
            AND (SELECT true FROM event_tag o
                  WHERE o.tag_key = ANY(?::bytea[]) AND o.kind = t.kind AND o.created_at = t.created_at AND o.seq = t.seq
                  LIMIT 1)""";

    private static final String AUTHOR_PROBE = " AND (SELECT true FROM event a WHERE a.seq = t.seq AND a.pubkey = ANY(?::bytea[]))";

    private static final String INSERT_TAGS = "INSERT INTO event_tag (tag_key, kind, created_at, seq) SELECT k, ?, ?, ? FROM unnest(?::bytea[]) AS k";
    private static final String DELETE_TAGS = "DELETE FROM event_tag WHERE tag_key = ANY(?::bytea[]) AND kind = ? AND created_at = ? AND seq = ?";

    private static final String SELECT_BY_IDS = "SELECT " + Sql.EVENT_COLUMNS + " FROM event WHERE id = ANY(?::bytea[])";

    private static final String LOCK = "SELECT pg_advisory_xact_lock(?)";
    private static final String NOTIFY = "SELECT pg_notify('" + CHANNEL + "', ?)";

    private final String instanceId;

    /**
     * @param instanceId identifies this process in notifications to other processes, {@code null} to send none
     */
    public PostgresDialect(String instanceId) {
        this.instanceId = instanceId;
    }

    @Override
    public List<String> schema(boolean clientMode) {
        return PostgresSchema.statements(clientMode);
    }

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

    /**
     * The statement returning the newest entries of the ranges. One text per driver and number of probes,
     * whatever the sizes of the lists.
     */
    static String topSql(Driver driver, int tagProbes, boolean authors) {
        return switch (driver) {
            case TIME -> "SELECT created_at, seq FROM event WHERE created_at BETWEEN ? AND ?" + ORDER + " LIMIT ?";
            case KIND -> top(false, KIND_RANGES,
                    "SELECT created_at, seq FROM event WHERE kind = r.kind AND created_at BETWEEN ? AND ?" + ORDER + " LIMIT ?");
            case AUTHOR -> top(false, KEY_KIND_RANGES,
                    "SELECT created_at, seq FROM event WHERE pubkey = r.key AND kind = r.kind AND created_at BETWEEN ? AND ?" + ORDER + " LIMIT ?");
            // DISTINCT: an event carrying several of the requested values appears once per value
            case TAG -> top(true, KEY_KIND_RANGES,
                    "SELECT t.created_at, t.seq FROM event_tag t WHERE t.tag_key = r.key AND t.kind = r.kind AND t.created_at BETWEEN ? AND ?"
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
               + ") top JOIN event e USING (seq) WHERE e.expires_at IS NULL OR e.expires_at > ?"
               + " ORDER BY top.created_at DESC, top.seq DESC";
    }

    static String countSql(Driver driver, int tagProbes, boolean authors) {
        return switch (driver) {
            case TIME -> "SELECT count(*) FROM event WHERE created_at BETWEEN ? AND ?";
            case KIND -> "SELECT count(*) FROM " + KIND_RANGES
                         + " JOIN event e ON e.kind = r.kind AND e.created_at BETWEEN ? AND ?";
            case AUTHOR -> "SELECT count(*) FROM " + KEY_KIND_RANGES
                           + " JOIN event e ON e.pubkey = r.key AND e.kind = r.kind AND e.created_at BETWEEN ? AND ?";
            case TAG -> "SELECT count(*) FROM " + KEY_KIND_RANGES
                        + " JOIN event_tag t ON t.tag_key = r.key AND t.kind = r.kind AND t.created_at BETWEEN ? AND ?"
                        + TAG_PROBE.repeat(tagProbes) + (authors ? AUTHOR_PROBE : "");
        };
    }

    static String enumerateKindsSql(Driver driver) {
        String table = driver == Driver.AUTHOR ? "event" : "event_tag";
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
        select.bindLong(index++, q.limit()).bindLong(index, q.now());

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
     * Binds the ranges, the time bounds and the probes.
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
        statement.bindLong(index++, q.since()).bindLong(index++, q.until());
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
    public List<Range> enumerateKinds(StoreConnection c, Driver driver, List<byte[]> keys) {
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
    public void insertTags(StoreConnection c, List<byte[]> tagKeys, int kind, long createdAt, long seq) {
        if (tagKeys.isEmpty()) {
            return;
        }
        StoreStatement insert = c.prepare(INSERT_TAGS).bindLong(1, kind).bindLong(2, createdAt).bindLong(3, seq).bindBytesArray(4, tagKeys);
        try {
            insert.execute();
        } finally {
            insert.reset();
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

    /**
     * Tells the other processes which events have been stored. Postgres delivers the notification on commit.
     */
    @Override
    public void afterStore(StoreConnection c, List<Long> seqs) {
        if (instanceId == null) {
            return;
        }
        StoreStatement notify = c.prepare(NOTIFY);
        payloads(instanceId, seqs, (payload, ignored) -> {
            notify.bindText(1, payload);
            try {
                notify.step();
            } finally {
                notify.reset();
            }
        });
    }

    /**
     * Payloads are {@code <instance>:<seq>,<seq>,...}, split if too long.
     */
    static void payloads(String instanceId, List<Long> seqs, BiConsumer<String, Integer> consumer) {
        StringBuilder payload = new StringBuilder(instanceId).append(':');
        int count = 0;
        for (long seq : seqs) {
            String value = Long.toString(seq);
            if (count > 0 && payload.length() + value.length() + 1 > MAX_PAYLOAD_LENGTH) {
                consumer.accept(payload.toString(), count);
                payload.setLength(instanceId.length() + 1);
                count = 0;
            }
            if (count++ > 0) {
                payload.append(',');
            }
            payload.append(value);
        }
        if (count > 0) {
            consumer.accept(payload.toString(), count);
        }
    }
}
