# nostr-relay-plugins

- [nostr-relay-plugin-pubkey-access](nostr-relay-plugin-pubkey-access/readme.md): who may publish, by public key
- [nostr-relay-plugin-rate-limit](nostr-relay-plugin-rate-limit/readme.md): how many events and requests a client may send

## Writing a plugin

A plugin is a library with Spring beans of the types in `nostr-relay-plugin-api`. Plugins decide what, the relay decides
how: it owns the order, the replies and the exemptions. Plugins run inside the relay, with all its rights.

The API is experimental: types annotated with `@Experimental` may change in any minor version.

| Interface | Purpose |
|---|---|
| `PublishPolicy` | decides which events are published: valid events only |
| `MessagePolicy` | decides which messages are handled, e.g. rate limits: all messages, also those that cannot be read |
| `CommandHandler` | handles events that ask the relay to do something: neither stored nor passed on to subscribers |
| `RelayInfoContributor` | adds to what the relay advertises (NIP-11) |
| `EventReader` | reads stored events; provided by the relay |
| `PubkeyAccess`, `PubkeyAccessManager` | who is allowed and banned; provided by `nostr-relay-plugin-pubkey-access` |

A plugin that accepts text notes only:

```java
@Order(200)
class TextNotesOnlyPolicy implements PublishPolicy {
    @Override
    public Decision check(PublishRequest request) {
        return request.event().getKind() == 1
                ? Decision.accept()
                : Decision.blocked("text notes only.");
    }
}

@AutoConfiguration
@ConditionalOnProperty("org.tbk.nostr.relay.plugin.text-notes-only.enabled")
class TextNotesOnlyAutoConfiguration {
    @Bean
    TextNotesOnlyPolicy textNotesOnlyPolicy() {
        return new TextNotesOnlyPolicy();
    }
}
```

It is off unless `org.tbk.nostr.relay.plugin.<name>.enabled: true`: adding the dependency alone changes nothing.

### Rules

- All policies must accept: the first refusal is the answer. `@Order` cheap checks first, those that query last.
- Policies are called concurrently, for every event or message: nothing slow. Answer from memory where possible. Policies
  SHOULD NOT query the application's datasource, least of all a `MessagePolicy`, or on SQLite, where it is the store's
  only writer connection. If one must read its table, use [`PluginReads`](#reading-tables), and look up single rows by
  primary key, as `pubkey-access` does. `EventReader` is fine.
- Limits count who sends: always the address, logged-in keys only on top, as anyone can log in with a new key. Never the
  author alone: anyone can send the events of an author again. Policies that count also see duplicates, and events that
  others refuse later.
- A policy or handler that throws refuses: `error: Internal error.` The log names the plugin, with a
  stack trace if `logging.level.org.tbk.nostr.relay.support.plugin: debug`.
- `Decision` adds the prefix of the message (e.g. `blocked:`), `Reply` does not.
- Do not switch exhaustively over reasons and message types: some may be added.

Exemptions are up to the relay. It ignores some refusals of a `PublishPolicy`:

| Event | `notAllowed`, `authRequired` | `blocked` | `rateLimited` |
|---|---|---|---|
| command | ignored | refused | refused |
| request to vanish (NIP-62), if the relay has or had events of the author | ignored | ignored | refused |
| any other | refused | refused | refused |

A `MessagePolicy` has no exemptions: refusing `EVENT` also refuses commands and requests to vanish, and refusing `AUTH`
keeps clients from logging in. `CLOSE` is never refused.

`authRequired` sends the client a challenge (NIP-42). The reply is `restricted:` if the client is logged in already, and
`blocked:` if NIP-42 is not enabled.

### Tables

Migrate them with `PluginSchema.migrate(dataSource, "<name>", MyPlugin.class)` of `nostr-relay-plugin-jdbc`. It has its own
Flyway history `nostr_relay_plugin_<name>_schema_history`.

- the scripts are in `migration/postgres` and `migration/sqlite` beside the given class; released scripts never change
- the name has lowercase letters, digits and `_`, and at most 23 characters: longer ones do not fit postgres
- names of tables start with `nostr_relay_plugin_<name>`
- no references to tables of the store, of other plugins or of the application
- read tables on startup: a missing one fails there, not on the first event

### Reading tables

Inject `PluginReads` of `nostr-relay-plugin-jdbc`. It does not wait for the store's writes on SQLite:

```java
String status = reads.read(jdbc -> jdbc.queryForObject("SELECT status FROM ...", String.class, key));
```

SQLite files in WAL mode are read through connections of their own, shared by all plugins. Everything else is read through
the application's datasource. Writes always use that one.

- outside a transaction, only what is committed is visible; within one of the application's datasource, its changes are, too
- queries must be short, as others wait for the same connections: on SQLite files in WAL mode at most 5 seconds, then they
  fail; elsewhere, as long as the pool of the application is set to
- slow queries are stopped after 5 seconds on postgres, but not on SQLite
- `org.tbk.nostr.relay.plugin.jdbc.sqlite-reader-pool-size` (default: 4) is the number of these connections

### Trusted clients

`Client#isTrusted()` is true for a tool of the operator: it connected from this machine to the trusted port
(`org.tbk.nostr.relay.trusted-port`, on `127.0.0.1`, off unless set). It says nothing about who the client is. Forwarded
headers cannot make a client trusted.

### Client address behind a proxy

No proxy is needed. Without one, forwarded headers must be off: nobody can choose their address then. They are off by
default, but on cloud platforms (e.g. Kubernetes) Spring Boot may turn them on: set
`server.request.header.forwarded.strategy: none` there.

`Client#address()` is the address of the connection, i.e. the one of the proxy. To get the one of the client
(`X-Forwarded-For`), set `server.request.header.forwarded.strategy`:

- `web-server` with Tomcat (recommended): the header counts if it is sent by a trusted proxy. These are private addresses,
  unless `server.tomcat.remoteip.internal-proxies` is set. The proxy may append to the header: the last address that is
  not one of a trusted proxy counts. If clients have such an address, too (e.g. in the local network, or users of an
  onion service, who arrive as localhost), they must not reach the relay around the proxy, and the proxy must replace the
  header: otherwise they choose their address.
- `web-server` with Jetty, and `framework`: the header of anyone counts, and its first address. The relay must not be
  reachable around the proxy, and the proxy must replace the header, not append to it: otherwise clients choose their
  address, and escape every limit.

`Forwarded` is ignored, unless `server.request.header.forwarded.naming` is `rfc-7239` (not supported by `web-server` with
Tomcat). Then it counts instead, and the proxy must replace it.

### Protocol features

NIPs are not plugins: they use the interceptors and validators of the relay (`RequestHandlerInterceptor`,
`EventValidator`), which may change with it.
