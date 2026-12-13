package org.tbk.nostr.store.internal;

/**
 * Statements shared by all engines.
 */
public final class Sql {
    public static final String EVENT_COLUMNS = "seq, id, pubkey, created_at, kind, tags, content, sig, expires_at";

    public static final String VANISH_UNTIL = "SELECT until FROM vanish WHERE pubkey = ?";

    // pending until the last event has been deleted
    public static final String VANISH_UPSERT = """
            INSERT INTO vanish (pubkey, until, pending) VALUES (?, ?, 1)
            ON CONFLICT (pubkey) DO UPDATE SET until = excluded.until, pending = 1
            WHERE excluded.until > vanish.until""";

    public static final String VANISH_DONE = "UPDATE vanish SET pending = 0 WHERE pubkey = ?";

    public static final String VANISH_PENDING = "SELECT pubkey FROM vanish WHERE pending = 1";

    public static final String VANISH_AUTHOR_EVENTS = "SELECT seq FROM event WHERE pubkey = ? AND created_at <= ? LIMIT ?";

    public static final String VANISH_GIFT_WRAPS = "SELECT created_at, seq FROM event_tag WHERE tag_key = ? AND kind = 1059 AND created_at <= ? LIMIT ?";

    // a deletion request of the author referencing the event by id
    public static final String TOMBSTONE_BY_ID = """
            SELECT 1 FROM event_tag t JOIN event d ON d.seq = t.seq
            WHERE t.tag_key = ? AND t.kind = 5 AND d.pubkey = ? AND (d.expires_at IS NULL OR d.expires_at > ?)
            LIMIT 1""";

    // a deletion request of the author referencing the address, not older than the event
    public static final String TOMBSTONE_BY_ADDRESS = """
            SELECT 1 FROM event_tag t JOIN event d ON d.seq = t.seq
            WHERE t.tag_key = ? AND t.kind = 5 AND t.created_at >= ? AND d.pubkey = ?
              AND (d.expires_at IS NULL OR d.expires_at > ?)
            LIMIT 1""";

    public static final String CURRENT_VERSION = "SELECT seq, id, created_at, expires_at FROM event WHERE pubkey = ? AND kind = ? AND d_key = ?";

    private static final String INSERT_EVENT = """
            INSERT INTO event (created_at, first_seen_at, expires_at, kind, id, pubkey, sig, d_key, tags, content)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    // the conflict target is always named: a bare ON CONFLICT would swallow unrelated collisions
    public static final String INSERT_REGULAR = INSERT_EVENT + "ON CONFLICT (id) DO NOTHING RETURNING seq";

    public static final String INSERT_ADDRESSED = INSERT_EVENT + "ON CONFLICT (pubkey, kind, d_key) WHERE d_key IS NOT NULL DO NOTHING RETURNING seq";

    public static final String DELETE_EVENT = "DELETE FROM event WHERE seq = ? RETURNING kind, created_at, tags";

    public static final String DELETE_TAG = "DELETE FROM event_tag WHERE tag_key = ? AND kind = ? AND created_at = ? AND seq = ?";

    public static final String TAG_EXISTS = "SELECT 1 FROM event_tag WHERE tag_key = ? AND kind = ? AND created_at = ? AND seq = ?";

    public static final String EVENT_BY_ID = "SELECT " + EVENT_COLUMNS + " FROM event WHERE id = ?";

    public static final String EVENT_REF_BY_ID = "SELECT seq, pubkey, kind, created_at FROM event WHERE id = ?";

    public static final String SEQ_BY_ID = "SELECT seq FROM event WHERE id = ?";

    public static final String EXPIRED = "SELECT seq FROM event WHERE expires_at <= ? LIMIT ?";

    public static final String EXPIRED_EXCEPT_DELETIONS = "SELECT seq FROM event WHERE expires_at <= ? AND kind <> 5 LIMIT ?";

    public static final String EVENT_BY_ADDRESS = "SELECT " + EVENT_COLUMNS + " FROM event WHERE pubkey = ? AND kind = ? AND d_key = ?";

    public static final String CREATED_BEFORE = "SELECT seq FROM event WHERE created_at < ? AND kind <> 5 ORDER BY created_at LIMIT ?";

    public static final String ORPHAN_TAGS = """
            SELECT t.tag_key, t.kind, t.created_at, t.seq FROM event_tag t
            WHERE NOT EXISTS (SELECT 1 FROM event e WHERE e.seq = t.seq) LIMIT ?""";

    // keeps the entries that are not computed from tags (their keys start with a zero byte)
    public static final String DELETE_ALL_TAGS = "DELETE FROM event_tag WHERE tag_key >= ?";

    public static final String EVENTS_AFTER_SEQ = "SELECT seq, kind, created_at, tags, d_key FROM event WHERE seq > ? ORDER BY seq LIMIT ?";

    public static final String UPDATE_D_KEY = "UPDATE event SET d_key = ? WHERE seq = ?";

    public static final String RELAY_ID = "SELECT relay_id FROM relay WHERE url = ?";

    public static final String RELAY_INSERT = "INSERT INTO relay (url) VALUES (?) ON CONFLICT (url) DO NOTHING RETURNING relay_id";

    public static final String EVENT_RELAY_INSERT = """
            INSERT INTO event_relay (seq, relay_id, first_seen_at) VALUES (?, ?, ?)
            ON CONFLICT (seq, relay_id) DO NOTHING""";

    public static final String EVENT_RELAY_DELETE = "DELETE FROM event_relay WHERE seq = ?";

    public static final String RELAYS_OF_EVENT = """
            SELECT r.url FROM event e
            JOIN event_relay er ON er.seq = e.seq
            JOIN relay r ON r.relay_id = er.relay_id
            WHERE e.id = ? ORDER BY er.first_seen_at, r.relay_id""";

    private Sql() {
        throw new UnsupportedOperationException();
    }
}
