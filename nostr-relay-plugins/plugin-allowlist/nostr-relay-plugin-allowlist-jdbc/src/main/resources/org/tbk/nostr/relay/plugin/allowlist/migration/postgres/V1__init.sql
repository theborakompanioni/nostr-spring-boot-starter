CREATE TABLE nostr_relay_plugin_allowlist (
    pubkey     text PRIMARY KEY,
    reason     text,
    created_at bigint NOT NULL,
    expires_at bigint
);
