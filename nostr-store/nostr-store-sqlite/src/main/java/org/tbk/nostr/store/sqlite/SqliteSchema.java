package org.tbk.nostr.store.sqlite;

import java.util.ArrayList;
import java.util.List;

/**
 * The schema on SQLite (3.37 or newer for {@code STRICT}).
 */
public final class SqliteSchema {
    private static final List<String> STORE = List.of("""
            CREATE TABLE event (
                seq           INTEGER PRIMARY KEY AUTOINCREMENT,
                created_at    INTEGER NOT NULL CHECK (created_at >= 0),
                first_seen_at INTEGER NOT NULL,
                expires_at    INTEGER,
                kind          INTEGER NOT NULL CHECK (kind BETWEEN 0 AND 65535),
                id            BLOB    NOT NULL CHECK (length(id) = 32),
                pubkey        BLOB    NOT NULL CHECK (length(pubkey) = 32),
                sig           BLOB    NOT NULL CHECK (length(sig) = 64),
                d_key         BLOB,
                tags          TEXT    NOT NULL,
                content       TEXT    NOT NULL
            ) STRICT""",
            // sqlite appends the rowid (seq) to every index entry
            "CREATE UNIQUE INDEX event_id ON event (id)",
            "CREATE INDEX event_author ON event (pubkey, kind, created_at)",
            "CREATE INDEX event_kind ON event (kind, created_at)",
            "CREATE INDEX event_time ON event (created_at)",
            "CREATE UNIQUE INDEX event_addr ON event (pubkey, kind, d_key) WHERE d_key IS NOT NULL",
            "CREATE INDEX event_expiry ON event (expires_at) WHERE expires_at IS NOT NULL", """
            CREATE TABLE event_tag (
                tag_key    BLOB    NOT NULL,
                kind       INTEGER NOT NULL,
                created_at INTEGER NOT NULL,
                seq        INTEGER NOT NULL,
                PRIMARY KEY (tag_key, kind, created_at, seq)
            ) STRICT, WITHOUT ROWID""", """
            CREATE TABLE vanish (
                pubkey  BLOB    PRIMARY KEY CHECK (length(pubkey) = 32),
                until   INTEGER NOT NULL,
                pending INTEGER NOT NULL
            ) STRICT, WITHOUT ROWID""",
            "CREATE INDEX vanish_pending ON vanish (pubkey) WHERE pending = 1");

    private static final List<String> CLIENT = List.of("""
            CREATE TABLE relay (
                relay_id INTEGER PRIMARY KEY AUTOINCREMENT,
                url      TEXT NOT NULL UNIQUE
            ) STRICT""", """
            CREATE TABLE event_relay (
                seq           INTEGER NOT NULL,
                relay_id      INTEGER NOT NULL,
                first_seen_at INTEGER NOT NULL,
                PRIMARY KEY (seq, relay_id)
            ) STRICT, WITHOUT ROWID""");

    private SqliteSchema() {
        throw new UnsupportedOperationException();
    }

    /**
     * @param clientMode whether to add the tables recording the relays an event has been seen on
     */
    public static List<String> statements(boolean clientMode) {
        List<String> statements = new ArrayList<>(STORE);
        if (clientMode) {
            statements.addAll(CLIENT);
        }
        return statements;
    }
}
