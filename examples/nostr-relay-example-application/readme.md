nostr-relay-example-application
===

A simple Nostr relay example application. Still WIP.

## Run

```shell
./gradlew -p examples/nostr-relay-example-application bootRun --args="--server.port=7000 --debug"
```

## Database

Events are stored with [nostr-store](../../nostr-store). SQLite is used by default
(`nostr_relay_example_application.db` in the working directory). The connection settings are part of the datasource
url (`application.yml`):

- `synchronous=FULL`: every commit is flushed to disk before the event is acknowledged (`OK true`), i.e. acknowledged
  events survive a power loss or OS crash. `synchronous=NORMAL` is faster (no flush per commit) and still safe against
  crashes of the application, but the last acknowledged events may be lost on a power loss or OS crash.
- `page_size`: applied when the database file is created.

To change a setting, override the whole url, e.g. via environment variable (keep all other settings):

```shell
SPRING_DATASOURCE_URL='jdbc:sqlite:nostr_relay_example_application.db?journal_mode=WAL&synchronous=NORMAL&temp_store=MEMORY&page_size=32768&mmap_size=30000000000'
```

Writes use a single connection (`spring.datasource.hikari.*`, sqlite allows one writer at a time), reads use a
separate pool of read-only connections (`org.tbk.nostr.store.sqlite.reader-pool-size`, defaults to the number of CPUs
minus two, at most 8), which are not blocked by writes. Requires `journal_mode=WAL` in the url (checked on startup).
The WAL file is reset only when no reader uses it: under constant read load it can grow
large (see [WAL checkpoints](https://sqlite.org/wal.html#avoiding_excessively_large_wal_files)).

The store migrates its tables (`nostr_store_*`) on start, with its own flyway history (`nostr_store_schema_history`),
after the application's flyway. Set `org.tbk.nostr.store.initialize-schema: false` to apply its SQL files yourself.
Tables of earlier versions of this example are left alone and not read: start with a new database.
Adding Spring Boot's flyway later to a database with these tables needs `spring.flyway.baseline-on-migrate: true` and
`spring.flyway.baseline-version: 0`.

Tag filters must be single letters (NIP-01): only single-letter tags are indexed.

## Requests to vanish (NIP-62)

A request to vanish (kind 62) deletes everything its author published up to the `created_at` of the request,
and the gift wraps (kind 1059) addressed to the author up to that time. These events are refused when sent again.
The request is not served to clients: the relay keeps the public key and the time only.

- **Which requests are applied** depends on `org.tbk.nostr.relay.hosts`, the public host names of the relay (e.g.
  `relay.example.org`, without scheme, port or path):
  - set: requests with a `relay` tag naming one of the hosts, or `ALL_RELAYS`. Only the host is compared:
    `wss://relay.example.org` and `ws://relay.example.org:8080/path` are the same relay. Other requests are refused.
  - not set (the default of this example): requests with `ALL_RELAYS` only. Requests naming a relay are refused,
    also those naming this one. The relay logs a warning on startup.
- Requests without `relay` tag, and requests dated more than 10 minutes in the future, are refused.
- Gift wraps are usually dated up to two days in the past (NIP-59): new messages to an author who keeps using
  the key are therefore refused for about two days after the request.
- The request is answered once the first events are deleted. Authors with more events than
  `org.tbk.nostr.store.delete-chunk-size` are deleted in the background: until that is done, queries may still
  return some of their events.
- With the pubkey access plugin, a request passes if its author has events here or has vanished before, also if the
  author is banned or not allowed anymore.
  Gift wraps are signed with one-time keys: they are refused, unless the plugin runs in `open` mode.
- Switch it off with `org.tbk.nostr.nip62.enabled: false`: kind 62 is then refused. While it is on, the relay does
  not start with `org.tbk.nostr.store.apply-vanish-requests: false`.

`org.tbk.nostr.store.delete-chunk-size` (default 1,000) is the number of events deleted per transaction. It matters
on SQLite, which has a single writer: other writes wait while a chunk is deleted, and the store pauses after every
chunk for as long as the chunk took. Measured on a desktop with an author of 50,000 events, while four clients kept
writing (about 700 events/s without the delete):

| `delete-chunk-size` | the author is gone after | other writes meanwhile | their latency (p50 / p99) |
|---------------------|--------------------------|------------------------|---------------------------|
| 200                 | 26 s                     | about 400/s            | 5 ms / 74 ms              |
| 500                 | 15 s                     | about 400/s            | 5 ms / 98 ms              |
| 1,000 (default)     | 12 s                     | about 400/s            | 5 ms / 137 ms             |

Lower it if writes must not wait longer than a few ten milliseconds, raise it to get large deletes done sooner.
On Postgres other writes are not held up; the value only decides how long the transactions are.

## Resources

### Database Schemas of other relays

- nostr-relay-nestjs: https://github.com/CodyTseng/nostr-relay-nestjs/tree/master/migrations
- nostr-rs-relay: https://github.com/scsibug/nostr-rs-relay/tree/master/src/repo
- nostream: https://github.com/Cameri/nostream/tree/main/migrations
- NostrPostr: https://github.com/Giszmo/NostrPostr/blob/master/NostrRelay/src/main/java/nostr/relay/DB.kt
- Nostra: https://github.com/lontivero/Nostra/blob/master/Nostra.Relay/Database.fs
- gnost-relay: https://github.com/barkyq/gnost-relay/blob/main/storage.go
- knostr: https://github.com/lpicanco/knostr/tree/master/src/main/resources/db/migration
