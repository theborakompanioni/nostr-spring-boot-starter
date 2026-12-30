# nostr-relay-plugin-pubkey-access

Decides who may publish events. A public key is allowed, banned or neither:

| `mode` | allowed | banned | neither |
|---|---|---|---|
| `restricted` (default) | accepted | refused | refused |
| `open` | accepted | refused | accepted |

```yaml
org.tbk.nostr.relay.plugin.pubkey-access:
  enabled: true
  mode: restricted        # or: open
  source: properties      # or: database
  allowed:                # hex or npub, with source properties only
    - npub1...
  banned: []              # hex or npub, with source properties only
  database:
    initialize-schema: true   # false: the table is not created, it must exist
```

Only publishing is restricted: anyone can read and authenticate (NIP-42). In `restricted` mode, the relay advertises
`limitation.restricted_writes` (NIP-11), and gift wraps (NIP-59) are refused, as they are signed with one-time keys.

Banning does not delete stored events. With `org.tbk.nostr.nip62.enabled` and an event store, authors who are banned or
not allowed anymore can still have their events deleted with a request to vanish.

## Database

With `source: database`, the keys are in the table `nostr_relay_plugin_pubkey_access` of the application's datasource
(postgres or sqlite). It has its own flyway history, and is migrated after the application's tables. Adding Spring Boot's
flyway later to a database with this table needs `spring.flyway.baseline-on-migrate: true`.

Change it with the bean `PubkeyAccessManager`. Allowing a banned key does nothing: lift the ban first. Changes count at
once, also those of other processes.

Every event is looked up in the table, by primary key: once if it is accepted, and at most twice if it is refused. If the
database cannot be reached, events are refused.

Inside a Spring transaction of the same datasource, changes join it and count when it is committed. All others are
committed at once.

## Former allowlist plugin

This plugin replaces `nostr-relay-plugin-allowlist`. The former one was on by default: this one needs `enabled: true`,
otherwise everyone may publish. The relay does not start with properties of
`org.tbk.nostr.plugin.allowlist` or `org.tbk.nostr.relay.plugin.allowlist`. Entries of its table are not taken over: add
them again.
