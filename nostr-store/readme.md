nostr-store
===

Stores Nostr events in SQLite or PostgreSQL. Works in any Spring Boot application, with or without a relay.

```groovy
implementation "io.github.theborakompanioni:nostr-store-starter:${nostrSpringBootStarterVersion}"
```

Inject `EventStore` anywhere:

```java
IngestResult result = store.ingest(event);
List<StoredEvent> notes = store.query(List.of(filter));
```

## Where are my events?

| Your application                    | Events are stored in                                                            |
|-------------------------------------|---------------------------------------------------------------------------------|
| sets `org.tbk.nostr.store.url`      | that database, and your databases are not used                                  |
| has one database                    | your database                                                                   |
| has several, one is `@Primary`      | the primary one                                                                 |
| has several, none is `@Primary`     | nowhere, until you set `org.tbk.nostr.store.data-source` or `...store.url`      |
| has none, or another kind (e.g. H2) | nowhere, until you set `org.tbk.nostr.store.url`                                |

The place is logged on startup.

Your tests run on H2? Set `org.tbk.nostr.store.url: 'jdbc:sqlite::memory:'` for them.

```yaml
org.tbk.nostr.store:
  # a database of their own
  url: 'jdbc:sqlite:nostr.db' # or 'jdbc:postgresql://localhost/nostr', with `username` and `password`
  # or: the bean name of one of your databases
  data-source: 'dataSource'
```

The store creates tables named `nostr_store_*` with its own flyway history (`nostr_store_schema_history`), and leaves
everything else alone. To apply its SQL files yourself, set `org.tbk.nostr.store.initialize-schema: false`. If your
application uses flyway on the same database and starts on a database that has the tables of the store already, it needs
`spring.flyway.baseline-on-migrate: true` and `spring.flyway.baseline-version: 0`. Without the latter, flyway skips your
first migration.

## What if the store cannot work?

Your application starts anyway. An error with the reason, and what to do, is logged, and calls of the store fail with the
same message. If the database just cannot be reached, the store tries again every 10 seconds.

Set `org.tbk.nostr.store.fail-fast: true` if your application is of no use without the store: it then fails to start.

## Transactions

| Events are stored in       | Within a transaction of your application                                             |
|----------------------------|--------------------------------------------------------------------------------------|
| your database              | events are kept if, and only if, your transaction commits                            |
| a database of their own    | events are saved at once, and stay if your transaction rolls back                    |

To store events in a database of their own only if your transaction commits, do it in a `@TransactionalEventListener`.

In your database:

- Your transaction sees the events it has stored. Listeners of the store, subscribers of a relay and other processes get
  them after the commit, and never after a rollback.
- A call that fails does not void your transaction: you can catch the exception and go on.
- The transaction, and savepoints in it, must be managed by Spring for the same `DataSource` (e.g. by
  `DataSourceTransactionManager` or `JpaTransactionManager`). JTA is not supported: use a database of their own.
- On PostgreSQL, others storing events of the same author wait for your transaction, and fail after
  `org.tbk.nostr.store.query-timeout` (10 seconds by default). Keep it short, and do not store events of the same author
  in a `REQUIRES_NEW` transaction within it.
- Requests to vanish and deletions of many events finish in the background, after the commit.
- SQLite has one writer at a time. In a transaction that has read before, storing fails at once with `SQLITE_BUSY` if
  somebody else wrote in the meantime: run the transaction again, or store before reading.

## Connections

In your database, the store takes at most half of a Hikari pool (4 connections of other pools) at a time, so there are
always some left for your application. Change it with `org.tbk.nostr.store.max-connections`. Within your transactions, it
uses the connection of the transaction. If there is none left, calls fail after the connection timeout of the pool (30
seconds by default), at the latest after twice that time.

**Web application with JPA?** Set `spring.jpa.open-in-view: false`. It is on by default, and each request then keeps its
connection to the end once it has used JPA: outside of a transaction, the store needs a second one, and many requests at
a time wait for each other. If you need the setting, call the store within a transaction.

The store brings HikariCP, and Spring Boot prefers it to other pools. If yours uses another one, keep it with
`spring.datasource.type`.

On PostgreSQL, one more connection is kept open beside your pool to hear about events stored by other processes. If you
do not need that, set `org.tbk.nostr.store.postgres.live-delivery: false`. It is off for pools other than Hikari, as the
connection would be one of the pool: set it to `true` if that is fine.

An in-memory SQLite database works with a pool of one connection only.

## SQLite

Your files are not changed: if yours is not in WAL mode, the store works without its faster reader pool.

A file of the store's own (`org.tbk.nostr.store.url`) is opened with good settings. Stored events survive a power loss. To
store faster, but maybe lose the last events then, change the url:

```yaml
org.tbk.nostr.store:
  url: 'jdbc:sqlite:nostr.db?synchronous=NORMAL' # other settings keep their defaults
```

Large deletes, e.g. requests to vanish (NIP-62), are split up, as other writes have to wait for them. Lower
`org.tbk.nostr.store.delete-chunk-size` if they wait too long: the delete takes longer then.

## Maintenance

Expired events (NIP-40) are not returned, but stay in the database until you delete them, e.g. with a `@Scheduled` method
calling `store.purgeExpired(1_000)`.

To switch the store off, set `org.tbk.nostr.store.enabled: false`.
