# nostr-relay-plugin-allowlist

Only authors on the list may publish events. The relay advertises `limitation.restricted_writes` (NIP-11).

```yaml
org.tbk.nostr.relay.plugin.allowlist:
  enabled: true
  source: properties      # or: database
  allowed:                # hex or npub; empty allows nobody
    - npub1...
  database:
    initialize-schema: true   # false: the table is not created, it must exist
    refresh-interval: 1m      # must be positive
```

With `source: database`, the list is the table `nostr_relay_plugin_allowlist` of the application's datasource
(postgres or sqlite), migrated with its own flyway history `nostr_relay_plugin_allowlist_schema_history` after the
application's migrations. Lookups are served from memory; `JdbcAllowlist#allow` and `#remove` change table and memory,
other changes are picked up on the next refresh. Entries with `expires_at` in the past do not count.
Inside a Spring transaction, `allow` and `remove` join it, and the in-memory list is read from the table again when it ends.
Adding Spring Boot's flyway later to a database with these tables needs `spring.flyway.baseline-on-migrate: true`.

Events for which an `AccessControlExemption` bean applies pass for any author. With `org.tbk.nostr.nip62.enabled` and an
event store, these are requests to vanish (kind 62) of authors that have events in the store or have vanished before, so
authors removed from the list can still have their events deleted.

The former prefix `org.tbk.nostr.plugin.allowlist` fails startup.

Gift wraps (NIP-59, kind 1059) are signed with one-time keys and are therefore refused. Only publishing is
restricted: anyone can read and authenticate (NIP-42). The list is checked after the validation of the event
and after authentication, i.e. `auth-required:` comes first.
