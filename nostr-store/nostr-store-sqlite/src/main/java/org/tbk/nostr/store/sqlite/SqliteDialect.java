package org.tbk.nostr.store.sqlite;

import org.tbk.nostr.store.QueryTimeoutException;
import org.tbk.nostr.store.StoredEvent;
import org.tbk.nostr.store.internal.Rows;
import org.tbk.nostr.store.internal.Sql;
import org.tbk.nostr.store.spi.EventRow;
import org.tbk.nostr.store.spi.Range;
import org.tbk.nostr.store.spi.RangeQuery;
import org.tbk.nostr.store.spi.RangeQuery.Driver;
import org.tbk.nostr.store.spi.StoreConnection;
import org.tbk.nostr.store.spi.StoreDialect;
import org.tbk.nostr.store.spi.StoreStatement;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * SQLite runs in the process of the application: a set of ranges is a loop of one small statement per range, merged
 * in a heap.
 */
public final class SqliteDialect implements StoreDialect {
    // expires_at is part of every index read here: expired events are skipped before a limit applies
    static final String BOUNDS = "created_at BETWEEN ? AND ? AND (expires_at IS NULL OR expires_at > ?)";
    static final String ORDER = " ORDER BY created_at DESC, seq DESC";

    // the index is named: the application picks it, not the query planner
    static final String RANGE_AUTHOR = "SELECT created_at, seq FROM nostr_store_event INDEXED BY nostr_store_event_author WHERE pubkey = ? AND kind = ? AND " + BOUNDS + ORDER;
    static final String RANGE_KIND = "SELECT created_at, seq FROM nostr_store_event INDEXED BY nostr_store_event_kind WHERE kind = ? AND " + BOUNDS + ORDER;
    static final String RANGE_TIME = "SELECT created_at, seq FROM nostr_store_event INDEXED BY nostr_store_event_time WHERE " + BOUNDS + ORDER;
    static final String RANGE_TAG = "SELECT created_at, seq FROM nostr_store_event_tag WHERE tag_key = ? AND kind = ? AND " + BOUNDS + ORDER;
    static final String LIMIT = " LIMIT ?";

    static final String COUNT_AUTHOR = "SELECT count(*) FROM nostr_store_event INDEXED BY nostr_store_event_author WHERE pubkey = ? AND kind = ? AND " + BOUNDS;
    static final String COUNT_KIND = "SELECT count(*) FROM nostr_store_event INDEXED BY nostr_store_event_kind WHERE kind = ? AND " + BOUNDS;
    static final String COUNT_TIME = "SELECT count(*) FROM nostr_store_event INDEXED BY nostr_store_event_time WHERE " + BOUNDS;
    static final String COUNT_TAG = "SELECT count(*) FROM nostr_store_event_tag WHERE tag_key = ? AND kind = ? AND " + BOUNDS;

    static final String NEXT_KIND_AUTHOR = "SELECT min(kind) FROM nostr_store_event INDEXED BY nostr_store_event_author WHERE pubkey = ? AND kind > ?";
    static final String NEXT_KIND_TAG = "SELECT min(kind) FROM nostr_store_event_tag WHERE tag_key = ? AND kind > ?";

    static final String PUBKEY_BY_SEQ = "SELECT pubkey FROM nostr_store_event WHERE seq = ?";
    static final String EVENT_BY_SEQ = "SELECT " + Sql.EVENT_COLUMNS + " FROM nostr_store_event WHERE seq = ?";

    static final String INSERT_TAG = "INSERT INTO nostr_store_event_tag (tag_key, kind, created_at, seq, expires_at) VALUES (?, ?, ?, ?, ?)";

    private static final int DEADLINE_CHECK_INTERVAL = 64;


    @Override
    public void lockAuthors(StoreConnection connection, List<byte[]> pubkeys) {
        // a single writer: writes are serial
    }

    @Override
    public List<StoredEvent> selectRanges(StoreConnection c, RangeQuery q) {
        TopRows top = new TopRows(q.limit());
        Residuals residuals = q.hasResiduals() ? new Residuals(c, q) : null;
        Deadline deadline = new Deadline(q.deadlineNanos());

        if (q.driver() == Driver.TIME) {
            StoreStatement select = c.prepare(RANGE_TIME + LIMIT).bindLong(1, q.since()).bindLong(2, q.until()).bindLong(3, q.now()).bindLong(4, q.limit());
            read(select, 0, top, null, deadline);
        } else {
            // with residual checks, a range is read until enough rows have passed them
            String sql = rangeSql(q.driver()) + (residuals == null ? LIMIT : "");
            StoreStatement select = c.prepare(sql);
            for (Range range : q.ranges()) {
                deadline.check();
                int index = 1;
                if (range.key() != null) {
                    select.bindBytes(index++, range.key());
                }
                select.bindLong(index++, range.kind()).bindLong(index++, q.since()).bindLong(index++, q.until()).bindLong(index++, q.now());
                if (residuals == null) {
                    select.bindLong(index, q.limit());
                }
                read(select, range.kind(), top, residuals, deadline);
            }
        }

        List<StoredEvent> events = new ArrayList<>(top.rows.size());
        StoreStatement fetch = c.prepare(EVENT_BY_SEQ);
        for (EventRow row : top.rows) {
            fetch.bindLong(1, row.seq());
            try {
                // the event may have been deleted in the meantime
                if (fetch.step()) {
                    events.add(Rows.event(fetch));
                }
            } finally {
                fetch.reset();
            }
        }
        return events;
    }

    private static void read(StoreStatement select, int kind, TopRows top, Residuals residuals, Deadline deadline) {
        try {
            while (select.step()) {
                EventRow row = new EventRow(select.getLong(1), select.getLong(2));
                // rows arrive newest first: once one is too old for the result, the rest of the range is, too
                if (!top.accepts(row)) {
                    break;
                }
                if (residuals != null) {
                    deadline.tick();
                    if (top.rows.contains(row) || !residuals.matches(kind, row)) {
                        continue;
                    }
                }
                top.add(row);
            }
        } finally {
            select.reset();
        }
    }

    private static String rangeSql(Driver driver) {
        return switch (driver) {
            case AUTHOR -> RANGE_AUTHOR;
            case TAG -> RANGE_TAG;
            case KIND -> RANGE_KIND;
            case TIME -> RANGE_TIME;
        };
    }

    @Override
    public List<StoredEvent> selectByIds(StoreConnection c, List<byte[]> ids) {
        List<StoredEvent> events = new ArrayList<>(ids.size());
        StoreStatement select = c.prepare(Sql.EVENT_BY_ID);
        for (byte[] id : ids) {
            select.bindBytes(1, id);
            try {
                if (select.step()) {
                    events.add(Rows.event(select));
                }
            } finally {
                select.reset();
            }
        }
        return events;
    }

    @Override
    public List<Range> enumerateKinds(StoreConnection c, Driver driver, List<byte[]> keys, long deadlineNanos) {
        StoreStatement next = c.prepare(driver == Driver.AUTHOR ? NEXT_KIND_AUTHOR : NEXT_KIND_TAG);
        Deadline deadline = new Deadline(deadlineNanos);
        List<Range> ranges = new ArrayList<>();
        for (byte[] key : keys) {
            long kind = -1;
            while (true) {
                deadline.tick();
                next.bindBytes(1, key).bindLong(2, kind);
                try {
                    if (!next.step() || next.isNull(1)) {
                        break;
                    }
                    kind = next.getLong(1);
                } finally {
                    next.reset();
                }
                ranges.add(new Range(key, (int) kind));
            }
        }
        return ranges;
    }

    @Override
    public long countRanges(StoreConnection c, RangeQuery q) {
        if (q.driver() == Driver.TIME) {
            return count(c.prepare(COUNT_TIME).bindLong(1, q.since()).bindLong(2, q.until()).bindLong(3, q.now()));
        }
        long count = 0;
        Deadline deadline = new Deadline(q.deadlineNanos());
        if (q.hasResiduals()) {
            Residuals residuals = new Residuals(c, q);
            StoreStatement select = c.prepare(RANGE_TAG);
            for (Range range : q.ranges()) {
                select.bindBytes(1, range.key()).bindLong(2, range.kind()).bindLong(3, q.since()).bindLong(4, q.until()).bindLong(5, q.now());
                try {
                    while (select.step()) {
                        deadline.tick();
                        if (residuals.matches(range.kind(), new EventRow(select.getLong(1), select.getLong(2)))) {
                            count++;
                        }
                    }
                } finally {
                    select.reset();
                }
            }
            return count;
        }
        StoreStatement select = c.prepare(switch (q.driver()) {
            case AUTHOR -> COUNT_AUTHOR;
            case TAG -> COUNT_TAG;
            default -> COUNT_KIND;
        });
        for (Range range : q.ranges()) {
            deadline.check();
            int index = 1;
            if (range.key() != null) {
                select.bindBytes(index++, range.key());
            }
            count += count(select.bindLong(index++, range.kind()).bindLong(index++, q.since()).bindLong(index++, q.until()).bindLong(index, q.now()));
        }
        return count;
    }

    private static long count(StoreStatement select) {
        try {
            return select.step() ? select.getLong(1) : 0;
        } finally {
            select.reset();
        }
    }

    @Override
    public void insertTags(StoreConnection c, List<byte[]> tagKeys, int kind, long createdAt, long seq, Long expiresAt) {
        StoreStatement insert = c.prepare(INSERT_TAG);
        for (byte[] tagKey : tagKeys) {
            insert.bindBytes(1, tagKey).bindLong(2, kind).bindLong(3, createdAt).bindLong(4, seq);
            if (expiresAt == null) {
                insert.bindNull(5);
            } else {
                insert.bindLong(5, expiresAt);
            }
            try {
                insert.execute();
            } finally {
                insert.reset();
            }
        }
    }

    @Override
    public void deleteTags(StoreConnection c, List<byte[]> tagKeys, int kind, long createdAt, long seq) {
        StoreStatement delete = c.prepare(Sql.DELETE_TAG);
        for (byte[] tagKey : tagKeys) {
            delete.bindBytes(1, tagKey).bindLong(2, kind).bindLong(3, createdAt).bindLong(4, seq);
            try {
                delete.execute();
            } finally {
                delete.reset();
            }
        }
    }

    /**
     * One statement per event: sqlite runs in-process, a statement costs no round trip.
     */
    @Override
    public void deleteSeenOn(StoreConnection c, long[] seqs) {
        StoreStatement delete = c.prepare(Sql.EVENT_RELAY_DELETE);
        for (long seq : seqs) {
            delete.bindLong(1, seq);
            try {
                delete.execute();
            } finally {
                delete.reset();
            }
        }
    }

    /**
     * The newest rows seen so far, at most {@code limit}.
     */
    private static final class TopRows {
        private final int limit;
        private final TreeSet<EventRow> rows = new TreeSet<>();

        TopRows(int limit) {
            this.limit = limit;
        }

        boolean accepts(EventRow row) {
            return rows.size() < limit || row.compareTo(rows.last()) < 0;
        }

        void add(EventRow row) {
            if (rows.add(row) && rows.size() > limit) {
                rows.pollLast();
            }
        }
    }

    /**
     * Conditions that the driving index cannot answer: further tag filters and authors of a tag-driven query.
     */
    private static final class Residuals {
        private final StoreStatement tagExists;
        private final StoreStatement pubkeyBySeq;
        private final List<List<byte[]>> tagProbes;
        private final Set<ByteBuffer> authors;

        Residuals(StoreConnection c, RangeQuery q) {
            this.tagExists = c.prepare(Sql.TAG_EXISTS);
            this.pubkeyBySeq = c.prepare(PUBKEY_BY_SEQ);
            this.tagProbes = q.tagProbes();
            if (q.authors() == null) {
                this.authors = null;
            } else {
                this.authors = new HashSet<>();
                q.authors().forEach(it -> authors.add(ByteBuffer.wrap(it)));
            }
        }

        boolean matches(int kind, EventRow row) {
            for (List<byte[]> anyOf : tagProbes) {
                boolean any = false;
                for (byte[] tagKey : anyOf) {
                    tagExists.bindBytes(1, tagKey).bindLong(2, kind).bindLong(3, row.createdAt()).bindLong(4, row.seq());
                    try {
                        if (tagExists.step()) {
                            any = true;
                            break;
                        }
                    } finally {
                        tagExists.reset();
                    }
                }
                if (!any) {
                    return false;
                }
            }
            if (authors != null) {
                pubkeyBySeq.bindLong(1, row.seq());
                try {
                    return pubkeyBySeq.step() && authors.contains(ByteBuffer.wrap(pubkeyBySeq.getBytes(1)));
                } finally {
                    pubkeyBySeq.reset();
                }
            }
            return true;
        }
    }

    /**
     * Probing a long range and listing the kinds of a key are checked against the deadline. Other reads are not:
     * they end at their limit, after the expired entries before it.
     */
    private static final class Deadline {
        private final long deadlineNanos;
        private int ticks;

        Deadline(long deadlineNanos) {
            this.deadlineNanos = deadlineNanos;
        }

        void tick() {
            if (++ticks % DEADLINE_CHECK_INTERVAL == 0) {
                check();
            }
        }

        void check() {
            if (System.nanoTime() > deadlineNanos) {
                throw new QueryTimeoutException("Query exceeded its deadline");
            }
        }
    }
}
