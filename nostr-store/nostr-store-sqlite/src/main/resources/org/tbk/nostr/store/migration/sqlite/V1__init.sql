CREATE TABLE nostr_store_event (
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
) STRICT;

-- sqlite appends the rowid (seq) to every index entry
CREATE UNIQUE INDEX nostr_store_event_id ON nostr_store_event (id);

-- seq is named, so that expires_at follows it: expired events are skipped without reading the table
CREATE INDEX nostr_store_event_author ON nostr_store_event (pubkey, kind, created_at, seq, expires_at);

CREATE INDEX nostr_store_event_kind ON nostr_store_event (kind, created_at, seq, expires_at);

CREATE INDEX nostr_store_event_time ON nostr_store_event (created_at, seq, expires_at);

CREATE UNIQUE INDEX nostr_store_event_addr ON nostr_store_event (pubkey, kind, d_key) WHERE d_key IS NOT NULL;

CREATE INDEX nostr_store_event_expiry ON nostr_store_event (expires_at) WHERE expires_at IS NOT NULL;

CREATE TABLE nostr_store_event_tag (
    tag_key    BLOB    NOT NULL,
    kind       INTEGER NOT NULL,
    created_at INTEGER NOT NULL,
    seq        INTEGER NOT NULL,
    expires_at INTEGER,
    PRIMARY KEY (tag_key, kind, created_at, seq)
) STRICT, WITHOUT ROWID;

-- the index entries of a deletion request: also those of the versions it deleted by id
CREATE INDEX nostr_store_event_tag_deletion ON nostr_store_event_tag (seq) WHERE kind = 5;

CREATE TABLE nostr_store_vanish (
    pubkey  BLOB    PRIMARY KEY CHECK (length(pubkey) = 32),
    until   INTEGER NOT NULL,
    pending INTEGER NOT NULL
) STRICT, WITHOUT ROWID;

CREATE INDEX nostr_store_vanish_pending ON nostr_store_vanish (pubkey) WHERE pending = 1;

CREATE TABLE nostr_store_relay (
    relay_id INTEGER PRIMARY KEY AUTOINCREMENT,
    url      TEXT NOT NULL UNIQUE
) STRICT;

CREATE TABLE nostr_store_event_relay (
    seq           INTEGER NOT NULL,
    relay_id      INTEGER NOT NULL,
    first_seen_at INTEGER NOT NULL,
    PRIMARY KEY (seq, relay_id)
) STRICT, WITHOUT ROWID;
