CREATE TABLE nostr_relay_plugin_pubkey_access (
    pubkey     text PRIMARY KEY,
    status     text NOT NULL CHECK (status IN ('allowed', 'banned')),
    reason     text,
    updated_at bigint NOT NULL
);
