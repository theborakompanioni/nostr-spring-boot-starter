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
Adding Spring Boot's flyway later to a database with these tables needs `spring.flyway.baseline-on-migrate: true`.

Tag filters must be single letters (NIP-01): only single-letter tags are indexed.

## Resources

### Database Schemas of other relays

- nostr-relay-nestjs: https://github.com/CodyTseng/nostr-relay-nestjs/tree/master/migrations
- nostr-rs-relay: https://github.com/scsibug/nostr-rs-relay/tree/master/src/repo
- nostream: https://github.com/Cameri/nostream/tree/main/migrations
- NostrPostr: https://github.com/Giszmo/NostrPostr/blob/master/NostrRelay/src/main/java/nostr/relay/DB.kt
- Nostra: https://github.com/lontivero/Nostra/blob/master/Nostra.Relay/Database.fs
- gnost-relay: https://github.com/barkyq/gnost-relay/blob/main/storage.go
- knostr: https://github.com/lpicanco/knostr/tree/master/src/main/resources/db/migration
