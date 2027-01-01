nostr-embedded-relay-example-application
===

An ordinary application that also is a relay: a guestbook with a page, an API, a login, a database and a websocket of its
own. Only [`GuestbookRelay`](src/main/java/org/tbk/nostr/example/embedded/GuestbookRelay.java) knows about Nostr:
messages of the guestbook are published as notes, and notes of Nostr clients are added to the guestbook.

What makes it a relay are two dependencies ([build.gradle](build.gradle)) and the place of the events
([application.yml](src/main/resources/application.yml)).

## Run

```shell
./gradlew -p examples/nostr-embedded-relay-example-application bootRun
```

- The guestbook: http://localhost:8080 (user `alice`, password `wonderland`)
- The relay: `ws://localhost:8080`, no login needed

Sign the guestbook:

```shell
curl -u alice:wonderland -H 'Content-Type: text/plain' -d 'GM' http://localhost:8080/api/guestbook
```

See [nostr-relay](../../nostr-relay/readme.md) for the settings of the relay, and [nostr-store](../../nostr-store/readme.md)
for where events are stored.
