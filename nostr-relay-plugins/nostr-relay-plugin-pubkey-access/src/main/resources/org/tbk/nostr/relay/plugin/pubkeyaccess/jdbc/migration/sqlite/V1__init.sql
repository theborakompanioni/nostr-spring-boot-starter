CREATE TABLE nostr_relay_plugin_pubkey_access (
    pubkey     TEXT PRIMARY KEY,
    status     TEXT NOT NULL CHECK (status IN ('allowed', 'banned')),
    reason     TEXT,
    updated_at INTEGER NOT NULL
) STRICT, WITHOUT ROWID;
