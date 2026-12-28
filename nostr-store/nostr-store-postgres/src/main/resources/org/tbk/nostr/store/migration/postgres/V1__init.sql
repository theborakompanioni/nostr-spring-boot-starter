CREATE TABLE nostr_store_event (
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
);

ALTER TABLE nostr_store_event ALTER COLUMN tags SET COMPRESSION lz4, ALTER COLUMN content SET COMPRESSION lz4;

CREATE UNIQUE INDEX nostr_store_event_id ON nostr_store_event (id);

-- expires_at is included: expired events are skipped without reading the table
CREATE INDEX nostr_store_event_author ON nostr_store_event (pubkey, kind, created_at, seq) INCLUDE (expires_at);

CREATE INDEX nostr_store_event_kind ON nostr_store_event (kind, created_at, seq) INCLUDE (expires_at);

CREATE INDEX nostr_store_event_time ON nostr_store_event (created_at, seq) INCLUDE (expires_at);

CREATE UNIQUE INDEX nostr_store_event_addr ON nostr_store_event (pubkey, kind, d_key) WHERE d_key IS NOT NULL;

CREATE INDEX nostr_store_event_expiry ON nostr_store_event (expires_at) WHERE expires_at IS NOT NULL;

CREATE TABLE nostr_store_event_tag (
    tag_key    bytea   NOT NULL,
    kind       integer NOT NULL,
    created_at bigint  NOT NULL,
    seq        bigint  NOT NULL,
    expires_at bigint,
    PRIMARY KEY (tag_key, kind, created_at, seq) INCLUDE (expires_at)
);

-- the index entries of a deletion request: also those of the versions it deleted by id
CREATE INDEX nostr_store_event_tag_deletion ON nostr_store_event_tag (seq) WHERE kind = 5;

CREATE TABLE nostr_store_vanish (
    pubkey  bytea  PRIMARY KEY CHECK (octet_length(pubkey) = 32),
    until   bigint NOT NULL,
    pending integer NOT NULL
);

CREATE INDEX nostr_store_vanish_pending ON nostr_store_vanish (pubkey) WHERE pending = 1;

CREATE TABLE nostr_store_relay (
    relay_id integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    url      text NOT NULL UNIQUE
);

CREATE TABLE nostr_store_event_relay (
    seq           bigint  NOT NULL,
    relay_id      integer NOT NULL,
    first_seen_at bigint  NOT NULL,
    PRIMARY KEY (seq, relay_id)
);
