[![Build](https://github.com/theborakompanioni/nostr-spring-boot-starter/actions/workflows/build.yml/badge.svg)](https://github.com/theborakompanioni/nostr-spring-boot-starter/actions/workflows/build.yml)
[![GitHub Release](https://img.shields.io/github/release/theborakompanioni/nostr-spring-boot-starter.svg?maxAge=3600)](https://github.com/theborakompanioni/nostr-spring-boot-starter/releases/latest)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.theborakompanioni/nostr-relay-starter.svg?maxAge=3600)](https://central.sonatype.com/artifact/io.github.theborakompanioni/nostr-relay-starter)
[![License](https://img.shields.io/github/license/theborakompanioni/nostr-spring-boot-starter.svg?maxAge=2592000)](https://github.com/theborakompanioni/nostr-spring-boot-starter/blob/master/LICENSE)


<p align="center">
    <img src="https://github.com/theborakompanioni/nostr-spring-boot-starter/blob/master/docs/assets/images/logo.png" alt="Logo" width="255" />
</p>

nostr-spring-boot-starter
===

Connects a Spring Boot application to [Nostr](https://github.com/nostr-protocol/nostr):
- publishes and fetches events, as a client of a relay
- turns the application into a relay of its own, with events stored in SQLite or PostgreSQL

Nostr is an open protocol for social applications. Users are key pairs: they sign events, e.g. notes, and exchange them
through servers called relays.

You need Java 25 and Spring Boot 4. The project is **experimental**: expect breaking changes.

## Publish and Fetch Events

Add the starter in its [latest version](https://central.sonatype.com/artifact/io.github.theborakompanioni/nostr-starter):

```groovy
implementation "io.github.theborakompanioni:nostr-starter:VERSION"
```

Choose a relay:

```yaml
org.tbk.nostr.template:
  relay-uri: 'wss://relay.example.org'
```

Inject `NostrTemplate`:

```java
@Bean
ApplicationRunner sayHello(NostrTemplate nostr) {
    return args -> {
        Signer signer = SimpleSigner.random(); // a new key pair
        Event note = MoreEvents.createFinalizedTextNote(signer, "GM");

        OkResponse ok = nostr.send(note).block(Duration.ofSeconds(5));
        System.out.println("Accepted: " + ok.getSuccess());

        nostr.fetchEventsByAuthor(signer.getPublicKey())
                .toIterable()
                .forEach(event -> System.out.println("Fetched: " + event.getContent()));
    };
}
```

## Run a Relay

Works with Spring MVC, not with WebFlux.

```groovy
implementation "io.github.theborakompanioni:nostr-relay-starter:VERSION"
implementation "io.github.theborakompanioni:nostr-store-starter:VERSION"
```

Choose where events are stored:

```yaml
org.tbk.nostr.store:
  url: 'jdbc:sqlite:nostr.db'
```

That is all: clients can connect to `ws://localhost:8080`. To react to their events:

```java
@EventListener
void onEvent(NostrEventReceived received) {
    System.out.println("Received: " + received.event().getContent());
}
```

**Everyone can connect and publish then**, also if your application has a login. Limit it with
[plugins](nostr-relay-plugins/readme.md), or [apply the security of your application](nostr-relay/readme.md#security).

## Examples

| Application                                                                         | Shows                                    |
|-------------------------------------------------------------------------------------|------------------------------------------|
| [nostr-client](examples/nostr-client-example-application/readme.md)                 | subscribing to new notes                 |
| [nostr-embedded-relay](examples/nostr-embedded-relay-example-application/readme.md) | a web application that also is a relay   |
| [nostr-relay](examples/nostr-relay-example-application/readme.md)                   | a standalone relay                       |
| [nostr-shell](examples/nostr-shell-example-application/readme.md)                   | a command line tool: keys, proof of work |
| [nostr-agentic](examples/nostr-agentic-example-application/readme.md)               | Nostr with AI                            |

## Supported NIPs

[NIPs](https://github.com/nostr-protocol/nips) are the specifications of Nostr.

- Relay: 1, 9, 11\*, 13\*, 18, 40, 42\*, 62\*, 70 (\* off by default: set e.g. `org.tbk.nostr.nip42.enabled: true`)
- Libraries: 1, 6, 9, 10, 11, 13, 18, 19, 21, 24, 25, 30, 38, 40, 42, 44, 45, 50, 59, 65, 70

## More

- [Relay](nostr-relay/readme.md): path, security, publishing events, replacing parts
- [Store](nostr-store/readme.md): which database is used, transactions, maintenance
- [Plugins](nostr-relay-plugins/readme.md): rate limits, who may publish, writing your own
- [Changelog](changelog.md): what changed in each version

Questions, bugs and ideas are welcome: create an [issue](https://github.com/theborakompanioni/nostr-spring-boot-starter/issues), or
read the [contributing guidelines](contributing.md). Licensed under the [Apache License](LICENSE).
