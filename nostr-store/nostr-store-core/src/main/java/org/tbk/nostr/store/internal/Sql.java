package org.tbk.nostr.store.internal;

/**
 * Statements shared by all engines.
 */
public final class Sql {
    public static final String EVENT_COLUMNS = "seq, id, pubkey, created_at, kind, tags, content, sig, expires_at";

    public static final String VANISH_UNTIL = "SELECT until FROM nostr_store_vanish WHERE pubkey = ?";

    // pending until the last event has been deleted
    public static final String VANISH_UPSERT = """
            INSERT INTO nostr_store_vanish (pubkey, until, pending) VALUES (?, ?, 1)
            ON CONFLICT (pubkey) DO UPDATE SET until = excluded.until, pending = 1
            WHERE excluded.until > nostr_store_vanish.until""";

    public static final String VANISH_DONE = "UPDATE nostr_store_vanish SET pending = 0 WHERE pubkey = ?";

    public static final String VANISH_PENDING = "SELECT pubkey FROM nostr_store_vanish WHERE pending = 1";

    public static final String VANISH_AUTHOR_EVENTS = "SELECT seq FROM nostr_store_event WHERE pubkey = ? AND created_at <= ? LIMIT ?";

    public static final String VANISH_GIFT_WRAPS = "SELECT created_at, seq FROM nostr_store_event_tag WHERE tag_key = ? AND kind = 1059 AND created_at <= ? LIMIT ?";

    // a scalar subquery is evaluated per index entry: a join may read all events of the author instead
    private static final String TOMBSTONE_REQUEST = """
            (SELECT true FROM nostr_store_event d
                          WHERE d.seq = t.seq AND d.pubkey = ? AND (d.expires_at IS NULL OR d.expires_at > ?))""";

    // a deletion request of the author referencing the event by id
    public static final String TOMBSTONE_BY_ID = """
            SELECT 1 FROM nostr_store_event_tag t
            WHERE t.tag_key = ? AND t.kind = 5 AND %s
            LIMIT 1""".formatted(TOMBSTONE_REQUEST);

    // a deletion request of the author referencing the address, not older than the event
    public static final String TOMBSTONE_BY_ADDRESS = """
            SELECT 1 FROM nostr_store_event_tag t
            WHERE t.tag_key = ? AND t.kind = 5 AND t.created_at >= ? AND %s
            LIMIT 1""".formatted(TOMBSTONE_REQUEST);

    public static final String CURRENT_VERSION = "SELECT seq, id, created_at, expires_at FROM nostr_store_event WHERE pubkey = ? AND kind = ? AND d_key = ?";

    private static final String INSERT_EVENT = """
            INSERT INTO nostr_store_event (created_at, first_seen_at, expires_at, kind, id, pubkey, sig, d_key, tags, content)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    // the conflict target is always named: a bare ON CONFLICT would swallow unrelated collisions
    public static final String INSERT_REGULAR = INSERT_EVENT + "ON CONFLICT (id) DO NOTHING RETURNING seq";

    public static final String INSERT_ADDRESSED = INSERT_EVENT + "ON CONFLICT (pubkey, kind, d_key) WHERE d_key IS NOT NULL DO NOTHING RETURNING seq";

    public static final String DELETE_EVENT = "DELETE FROM nostr_store_event WHERE seq = ? RETURNING kind, created_at, tags";

    // the index entries of a deletion request: its tags, and the versions it deleted by id
    public static final String DELETE_TAGS_OF_DELETION = "DELETE FROM nostr_store_event_tag WHERE kind = 5 AND seq = ?";

    public static final String DELETE_TAG = "DELETE FROM nostr_store_event_tag WHERE tag_key = ? AND kind = ? AND created_at = ? AND seq = ?";

    public static final String TAG_EXISTS = "SELECT 1 FROM nostr_store_event_tag WHERE tag_key = ? AND kind = ? AND created_at = ? AND seq = ?";

    public static final String EVENT_BY_ID = "SELECT " + EVENT_COLUMNS + " FROM nostr_store_event WHERE id = ?";

    public static final String EVENT_REF_BY_ID = "SELECT seq, pubkey, kind, created_at FROM nostr_store_event WHERE id = ?";

    public static final String SEQ_BY_ID = "SELECT seq FROM nostr_store_event WHERE id = ?";

    public static final String EXPIRED = "SELECT seq FROM nostr_store_event WHERE expires_at <= ? LIMIT ?";

    public static final String EXPIRED_EXCEPT_DELETIONS = "SELECT seq FROM nostr_store_event WHERE expires_at <= ? AND kind <> 5 LIMIT ?";

    public static final String EVENT_BY_ADDRESS = "SELECT " + EVENT_COLUMNS + " FROM nostr_store_event WHERE pubkey = ? AND kind = ? AND d_key = ?";

    public static final String CREATED_BEFORE = "SELECT seq FROM nostr_store_event WHERE created_at < ? AND kind <> 5 ORDER BY created_at LIMIT ?";

    public static final String RELAY_ID = "SELECT relay_id FROM nostr_store_relay WHERE url = ?";

    public static final String RELAY_INSERT = "INSERT INTO nostr_store_relay (url) VALUES (?) ON CONFLICT (url) DO NOTHING RETURNING relay_id";

    public static final String EVENT_RELAY_INSERT = """
            INSERT INTO nostr_store_event_relay (seq, relay_id, first_seen_at) VALUES (?, ?, ?)
            ON CONFLICT (seq, relay_id) DO NOTHING""";

    public static final String EVENT_RELAY_DELETE = "DELETE FROM nostr_store_event_relay WHERE seq = ?";

    public static final String RELAYS_OF_EVENT = """
            SELECT r.url FROM nostr_store_event e
            JOIN nostr_store_event_relay er ON er.seq = e.seq
            JOIN nostr_store_relay r ON r.relay_id = er.relay_id
            WHERE e.id = ? ORDER BY er.first_seen_at, r.relay_id""";

    private Sql() {
        throw new UnsupportedOperationException();
    }
}
