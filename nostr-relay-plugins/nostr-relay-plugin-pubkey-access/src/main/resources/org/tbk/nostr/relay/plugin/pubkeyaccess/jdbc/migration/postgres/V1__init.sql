CREATE TABLE nostr_relay_plugin_pubkey_access (
    -- hex: compared bytewise, as on sqlite
    pubkey     text COLLATE "C" PRIMARY KEY,
    status     text NOT NULL CHECK (status IN ('allowed', 'banned')),
    reason     text,
    updated_at bigint NOT NULL
);
