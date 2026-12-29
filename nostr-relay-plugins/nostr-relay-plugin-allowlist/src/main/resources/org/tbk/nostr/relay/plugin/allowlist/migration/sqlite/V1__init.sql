CREATE TABLE nostr_relay_plugin_allowlist (
    pubkey     TEXT PRIMARY KEY,
    reason     TEXT,
    created_at INTEGER NOT NULL,
    expires_at INTEGER
) STRICT;
