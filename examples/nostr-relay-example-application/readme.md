nostr-relay-example-application
===

A standalone relay. On top of [nostr-relay](../../nostr-relay/readme.md) and [nostr-store](../../nostr-store/readme.md), it
greets clients when they connect, and regularly deletes expired events (NIP-40).

## Run

```shell
./gradlew -p examples/nostr-relay-example-application bootRun
```

- The relay: `ws://localhost:8080`
- Its home page: http://localhost:8080

Events are stored in a SQLite database in the directory of the example. See [application.yml](src/main/resources/application.yml) for the
settings, and set `org.tbk.nostr.relay.hosts` before you deploy it, see
[requests to vanish](../../nostr-relay/readme.md#requests-to-vanish).
