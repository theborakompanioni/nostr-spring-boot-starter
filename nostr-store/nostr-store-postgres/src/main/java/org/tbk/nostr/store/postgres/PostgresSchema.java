package org.tbk.nostr.store.postgres;

import java.util.ArrayList;
import java.util.List;

/**
 * The schema on Postgres (14 or newer for lz4 column compression).
 */
public final class PostgresSchema {
    private static final List<String> STORE = List.of("""
            CREATE TABLE event (
                seq           bigint  GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                created_at    bigint  NOT NULL CHECK (created_at >= 0),
                first_seen_at bigint  NOT NULL,
                expires_at    bigint,
                kind          integer NOT NULL CHECK (kind BETWEEN 0 AND 65535),
                id            bytea   NOT NULL CHECK (octet_length(id) = 32),
                pubkey        bytea   NOT NULL CHECK (octet_length(pubkey) = 32),
                sig           bytea   NOT NULL CHECK (octet_length(sig) = 64),
                d_key         bytea,
                tags          text    NOT NULL,
                content       text    NOT NULL
            )""",
            "ALTER TABLE event ALTER COLUMN tags SET COMPRESSION lz4, ALTER COLUMN content SET COMPRESSION lz4",
            "CREATE UNIQUE INDEX event_id ON event (id)",
            "CREATE INDEX event_author ON event (pubkey, kind, created_at, seq)",
            "CREATE INDEX event_kind ON event (kind, created_at, seq)",
            "CREATE INDEX event_time ON event (created_at, seq)",
            "CREATE UNIQUE INDEX event_addr ON event (pubkey, kind, d_key) WHERE d_key IS NOT NULL",
            "CREATE INDEX event_expiry ON event (expires_at) WHERE expires_at IS NOT NULL", """
            CREATE TABLE event_tag (
                tag_key    bytea   NOT NULL,
                kind       integer NOT NULL,
                created_at bigint  NOT NULL,
                seq        bigint  NOT NULL,
                PRIMARY KEY (tag_key, kind, created_at, seq)
            )""", """
            CREATE TABLE vanish (
                pubkey  bytea  PRIMARY KEY CHECK (octet_length(pubkey) = 32),
                until   bigint NOT NULL,
                pending integer NOT NULL
            )""",
            "CREATE INDEX vanish_pending ON vanish (pubkey) WHERE pending = 1");

    private static final List<String> CLIENT = List.of("""
            CREATE TABLE relay (
                relay_id integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
                url      text NOT NULL UNIQUE
            )""", """
            CREATE TABLE event_relay (
                seq           bigint  NOT NULL,
                relay_id      integer NOT NULL,
                first_seen_at bigint  NOT NULL,
                PRIMARY KEY (seq, relay_id)
            )""");

    private PostgresSchema() {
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
