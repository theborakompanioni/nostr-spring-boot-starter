nostr-relay
===

Makes any Spring Boot application (Spring MVC) a Nostr relay.

## Setup

```groovy
implementation "io.github.theborakompanioni:nostr-relay-starter:${nostrSpringBootStarterVersion}"
implementation "io.github.theborakompanioni:nostr-store-starter:${nostrSpringBootStarterVersion}"
```

```yaml
org.tbk.nostr.store:
  url: 'jdbc:sqlite:nostr.db'
```

That is all: clients can connect to `ws://localhost:8080`. If something is missing, the log says what to do. Without a
database, the application starts nevertheless, but the relay cannot store events, see
[nostr-store](../nostr-store/readme.md#what-if-the-store-cannot-work).

To keep events in a database of your application instead, leave out the url, see [nostr-store](../nostr-store/readme.md).

[nostr-embedded-relay](../examples/nostr-embedded-relay-example-application/readme.md) is an ordinary application (pages,
an API, a login, a database, a websocket of its own) that also is a relay.

## Path

```yaml
org.tbk.nostr.relay:
  websocket-path: '/relay' # default: '/'
```

Only websocket clients are served there, and relay information (NIP-11) if `org.tbk.nostr.nip11.enabled` is set: your
home page can be at the same path. If a websocket of your application has the same path, the application does not start.

The path is like any other path of your application:

- It is relative to `server.servlet.context-path` and `spring.mvc.servlet.path`. If you use one of them, choose a path: by
  default, clients would need the slash at the end, e.g. `ws://localhost:8080/app/`.
- `/relay` is not `/relay/`: clients, and your security rules, need the path as you configured it. Prefer one without a
  slash at the end, as many clients remove it.

## Security

Everyone can connect to the relay, also web clients of other sites, and also if your application has a login: you do not
have to change your security configuration. Nothing else gets public. To apply the security of your application to the relay, too:

```yaml
org.tbk.nostr.relay:
  public-access: false
```

Your security configuration (Spring Security) then decides who may connect to the path of the relay. Web clients of other
sites are refused, as they could use the login of their visitors. If your own pages are refused, too, your application is
behind a proxy and does not know its public address: set `server.request.header.forwarded.strategy`, see
[plugins](../nostr-relay-plugins/readme.md#client-address-behind-a-proxy).

Who may publish, and how much, is up to [plugins](../nostr-relay-plugins/readme.md).

## Switch it off

```yaml
org.tbk.nostr.relay:
  enabled: false
```

The store stays, see `org.tbk.nostr.store.enabled`. Inject `ObjectProvider<NostrRelayPublisher>` if your application must
work without the relay.

## Publish events

```java
Signer signer = SimpleSigner.random(); // or `SimpleSigner.fromPrivateKeyHex(..)`, to publish with the same key again
OkResponse ok = nostrRelayPublisher.publish(MoreEvents.createFinalizedTextNote(signer, "GM"));
```

The event is stored and passed on to subscribers, as if a client had sent it. It must be valid, but plugins are not
asked. If your transaction is on the database of the store, both happen once it commits. Otherwise they happen at once:
use a `@TransactionalEventListener` if that is too early.

Events stored with `EventStore` directly reach subscribers as well, but are not validated.

With a `NostrSupport` of your own, replaceable and expiring events and deletion requests are refused if it also is a
`Nip1Support`, `Nip40Support` or `Nip9Support`: define a `NostrRelayPublisher` to publish them.

## React to events

```java
@EventListener
void onEvent(NostrEventReceived received) {
    log.info("Received {}", received.event().getContent());
}
```

Called for each new event of a client after it has been stored (ephemeral events are not), before the client gets its
answer: add `@Async` if it takes long. Exceptions are logged, and do not affect the client. Events published by your application are not among them.

## Requests to vanish

With a request to vanish (NIP-62), authors have everything deleted that they published until then, and the gift wraps
sent to them. These events are refused if they are sent again. Such requests are refused unless you enable them:

```yaml
org.tbk.nostr.nip62:
  enabled: true
org.tbk.nostr.relay:
  hosts: ['relay.example.org'] # the public host names of the relay, without scheme, port or path
```

- A request must name one of the hosts, or all relays. Without `hosts`, only requests to all relays are accepted.
- It is not served to clients: the relay keeps the public key and the time only.
- If an author has many events, some may still be returned until all are deleted.
- Gift wraps are usually dated up to two days back (NIP-59). If authors keep using their key, new ones are therefore
  refused for about two days.

## Replace parts

Every part of the relay is replaced by a bean of the same type of your application, e.g.

| Bean                  | Purpose                                                                       |
|-----------------------|-------------------------------------------------------------------------------|
| `NostrSupport`        | stores and finds events; if you define it, `nostr-store` is not needed        |
| `NostrRelayPublisher` | publishes events of your application                                          |
| `SubscriptionSupport` | keeps the subscriptions of clients                                            |
| `EventRequestHandler` | answers `EVENT` messages (`ReqRequestHandler` and others alike)               |

Beans of type `EventValidator` and `RequestHandlerInterceptor` are added to those of the relay. Policies are best
written as [plugins](../nostr-relay-plugins/readme.md).

## Limitations

- Only servlet applications (Spring MVC) are supported. Do not add the starter to a reactive one (Spring WebFlux): it brings
  Spring MVC, and Spring Boot would start a servlet application instead.
- Expired events (NIP-40) are not served, but stay in the store until you delete them, see
  [nostr-store](../nostr-store/readme.md#maintenance).
