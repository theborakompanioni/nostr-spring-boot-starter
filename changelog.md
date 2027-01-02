# Changelog
All notable changes to this project will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.0.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]
### Breaking
- relay: everyone can connect to the relay, also if the application has security rules; set
  `org.tbk.nostr.relay.public-access: false` to apply them
- relay: `org.tbk.nostr.relay.websocket-path` is relative to the context path, also for relay information (NIP-11),
  case-sensitive, and a plain path: without wildcards, spaces or other special characters
- relay: fails to start if the application has a websocket of its own at the path of the relay
- relay: websockets are not enabled for the application anymore: add `@EnableWebSocket` to use your own; the message
  buffer size of the web server is not changed
- relay: beans of the auto-configuration are renamed (`nostrRelay...`); `NostrRelayProperties` has new fields;
  `NostrWebSocketHandlerDispatcher` is not injected by type anymore
- relay: sessions do not have the attributes of the HTTP session of the application anymore
- relay-starter: does not bring `spring-boot-starter-security` anymore
- relay-utils: `MoreHttpRequests.requestUriMatches` is removed, see `RequestPathMatcher`
- relay-nip11: requests to read only are answered (`GET`, `HEAD` and their preflight requests)
- store: the application starts if the store cannot be opened; set `org.tbk.nostr.store.fail-fast: true` to fail
- store: takes part in transactions of the application
- store: takes at most half of the connection pool, see `org.tbk.nostr.store.max-connections`
- store: does not change SQLite databases of the application anymore (page size, incremental vacuum, `PRAGMA optimize` for
  new connections)
- store: events of other processes (postgres) are not received with pools other than Hikari, unless
  `org.tbk.nostr.store.postgres.live-delivery` is `true`
- store-starter: does not bring `spring-boot-starter-jdbc` anymore

### Added
- relay: any servlet application becomes a relay with `nostr-relay-starter` and `nostr-store-starter`, see the
  [readme](nostr-relay/readme.md)
- relay: `org.tbk.nostr.relay.enabled: false` switches the relay and its plugins off
- relay: `NostrRelayPublisher` publishes events of the application, `NostrEventReceived` tells it about events of clients
- relay: says what to do if it cannot start, and warns in reactive applications
- relay-store: new module, keeps the events of the relay in the store; events stored by the application reach subscribers
- store: `org.tbk.nostr.store.url` stores events in a database of their own, `org.tbk.nostr.store.data-source` picks
  one of several, see the [readme](nostr-store/readme.md)
- starter, template: bring `nostr-core`, to create and sign events
- embedded-relay-example: new example, an ordinary application that also is a relay

## [0.7.0] - 2026-12-31
### Breaking
- Java 25 is required (was 21)
- plugin-pubkey-access: replaces the allowlist plugin and all its modules. A key is allowed or banned; with
  `mode: restricted` (default) only allowed keys may publish, with `open` everyone but banned ones
- plugin-pubkey-access: properties are in `org.tbk.nostr.relay.plugin.pubkey-access`, former ones fail startup; the plugin
  is off unless `enabled: true` (the allowlist plugin was on by default); an empty list allows nobody;
  `source: properties|database` picks where the keys are
- plugin-pubkey-access: the new table `nostr_relay_plugin_pubkey_access` is queried for every event; entries of
  `plugin_allowlist_entry` must be added again; JPA is no longer used
- plugin-pubkey-access: checks events after their validation and after authentication, and nothing else, i.e. anyone can
  authenticate (NIP-42); requests to vanish (NIP-62) of authors with events in the store, or who have vanished before,
  pass
- relay: `org.tbk.nostr.nip42.relay-hosts` is now `org.tbk.nostr.relay.hosts` (still required when NIP-42 is
  enabled)
- relay-example: JPA is no longer used
- relay: requests to vanish (NIP-62, kind 62) are refused unless `org.tbk.nostr.nip62.enabled` (they were stored
  like other events)
- relay: requests to vanish (NIP-62, kind 62) are not passed on to subscribers
- relay-example: requests to vanish (NIP-62, kind 62) are applied: without `org.tbk.nostr.relay.hosts` only those
  addressed to all relays (see the readme of the example)
- relay-example: events are stored with `nostr-store` instead of JPA. Tables of earlier versions are left alone and not
  read: start with a new database. Deleted and replaced events are removed at once (the deletion request is kept), events with NUL
  characters are stored on postgres too, and the sqlite reader pool is sized with
  `org.tbk.nostr.store.sqlite.reader-pool-size` (was `spring.datasource.reader.hikari.*`)
- relay-example: `purge.batch-size` is removed: expired events are deleted in transactions of
  `org.tbk.nostr.store.delete-chunk-size`
- base: `Kinds` and its constants are `final`
NIP-01 compliance (relay behaviour visible to clients):
- relay: duplicate events are acknowledged with `["OK", <id>, true, "duplicate: ..."]` (was `false`)
- relay-nip1: replaced versions of replaceable/addressable events are deleted after the new version has been handled
  (stored), instead of before: previously both versions were lost if the new version was not stored (e.g. refused by
  a subsequent interceptor or on storage errors)
- relay-nip1: older versions of replaceable/addressable events (and versions with the same `created_at` but a
  greater id) are acknowledged with `true` and a `duplicate:` prefix (was `false` with an `error:` prefix)
- relay: `CLOSE` messages are not answered anymore (NIP-01 defines no response, `CLOSED` is only sent when the relay
  refuses or ends a subscription)
- relay: invalid `REQ`/`COUNT` messages (e.g. malformed filters) are refused with `CLOSED` (`invalid:` prefix) instead of
  `NOTICE`, unless the subscription id is invalid (it is not sent back) or the JSON is malformed (this includes duplicate
  keys); unreadable `EVENT` and `AUTH` messages with a readable id are
  answered with `["OK", <id>, false, "invalid: <reason>"]` instead of `NOTICE`
- relay: filters follow NIP-01 strictly: empty lists (e.g. `"ids": []`, `"#e": []`)
  match nothing, `limit: 0` returns no stored events (but the subscription stays active), `ids`/`authors`/`#e`/`#p`
  must be 64-character lowercase hex strings, kinds must be between 0 and 65535, subscription ids must have
  1 to 64 characters; `null` values are treated as absent and integral
  floating point numbers (e.g. `1.0`) are accepted (read exactly: `10.0000000000000001` is refused); tag filters
  other than single letters (e.g. `#alt`) are refused with `CLOSED` and an `unsupported:` prefix (they were ignored,
  i.e. the filter matched more events than requested)
- relay: limits above `max-limit-per-filter` are clamped instead of refused (except for those above
  4294967295), filters without `limit` get the new `default-limit` (defaults to `min(100, max-limit-per-filter)`), or the number of their `ids` if greater (i.e. a
  filter with more `ids` than the advertised NIP-11 `default_limit` returns all of them, up to `max_limit`)
- relay: events with the same `created_at` are returned by lowest id first
- relay: unhandled errors are answered with the response the message requires (`OK` for `EVENT`/`AUTH`, `CLOSED` for
  `REQ`/`COUNT`) with message `error: Internal error.` instead of closing the session - unless a response has already
  been sent (e.g. an `OK` for an event stored before a subsequent interceptor failed); errors while loading stored
  events of a `REQ` are answered with `CLOSED` instead of `NOTICE`
- relay: a refused `REQ` (invalid, refused by an interceptor or failed) removes an existing subscription with the same
  id (NIP-01: a `REQ` replaces the subscription with the same id)
- relay: subscriptions are registered before the stored events are queried (previously after `EOSE`, i.e. events
  stored in the meantime were missed): live events may be sent before `EOSE`, and an event may be sent twice (as
  stored and as live event) - clients must deduplicate events by id
- relay: live subscriptions are filtered by `search` (NIP-50, previously ignored, i.e. every event matched)
- relay: events with `created_at` <= 0 are rejected; values of `k` tags are not validated anymore (NIP-22 and NIP-73
  use non-numeric values)
- relay: ephemeral events are acknowledged with `true` and passed on to subscribers without being stored (was handled
  by `EphemeralEventInterceptor`)
- relay: `AUTH` events (kind 22242) sent via `EVENT` are rejected
- relay: `OK` messages keep all standardized machine-readable prefixes (`duplicate:`, `pow:`, `blocked:`,
  `rate-limited:`, `invalid:`, `restricted:`, `mute:`, `error:`, `auth-required:`)
- relay-nip9: deletion requests delete referenced `a` coordinates only up to their own `created_at`, are never applied
  to other deletion requests, and events with an existing deletion request are rejected with `blocked:` (or deleted,
  if the deletion request has been stored concurrently); deletion is performed synchronously
- relay-nip11: the relay information document advertises `limitation.max_limit`, `limitation.default_limit` and
  `limitation.max_subid_length`
- relay-nip11: the relay information document is served with content type `application/nostr+json` and CORS headers,
  `OPTIONS` preflight requests are answered with `204`, `HEAD` requests are supported and the `Accept` header is
  parsed as list of media types
- relay-nip18: reposts with empty content are accepted (requiring an `e` tag, or an `a` tag for generic reposts);
  unreadable reposts are rejected with `invalid:` (was `error:`)
- relay-nip40: expired events (`expiration` <= now) are rejected with `invalid: Event has expired.` (was accepted and
  expired immediately); expiring events are marked synchronously (before the `OK` message is sent); `expiration`
  values that cannot be represented as `Instant` are ignored
- relay-nip42: the new property `org.tbk.nostr.nip42.relay-hosts` is required when NIP-42 is enabled (the
  application fails to start otherwise): the host of the `relay` tag of auth events must match one of them (the host
  the client connected to is not used, as the Host header is controlled by the client and would allow replaying auth
  events created for other relays); authentication errors use the `invalid:` prefix; multiple public keys may be
  authenticated per connection; a failed authentication does not revoke previous authentications; entries of
  `relay-hosts` must be host names (without scheme, port or path) - the property is validated also if a custom
  `AuthRequestHandler` is provided
- relay-nip70: protected events are rejected with `auth-required:` when the client is not authenticated,
  `restricted:` when authenticated with another key, and `blocked:` when NIP-42 is disabled; reposts embedding a
  protected event are rejected

API:
- update nostr-proto to 0.7.0 (see its changelog): `ids`, `authors` and `kinds` of `Filter` are `IdList`/`KindList`
  messages (e.g. `setKinds(KindList.newBuilder().addValues(1))` instead of `addKinds(1)`), `since`, `until` and
  `limit` have presence (e.g. `hasLimit()`), messages of unknown types are read as `UNKNOWN`, hex is read only in
  lowercase, and `protobuf-java-util` (and with it Gson) is no longer a runtime dependency
- nostr-core: `MoreFilters#matches`: an empty `ids`, `authors` or `kinds` list matches no event (absent ones match all)
- relay: messages of unknown types (e.g. `NEG-OPEN` of NIP-77) are passed to the `UnknownRequestHandler`, which
  answers with a `NOTICE`; events with empty tags (`[]`) or non-string tag values (e.g. `["t",1]`) are refused with
  `invalid:` and the reason; the `NOTICE` texts for unreadable messages changed (e.g. `Invalid JSON`)
- client, template: messages of unknown types (e.g. `NEG-MSG`) are passed on as `UNKNOWN` responses (the client
  skipped them as unreadable, the template failed)
- relay-core: remove `MaxLimitPerFilterInterceptor` (limits are clamped by `NostrRequestReader`)
- relay-nip1: remove `EphemeralEventInterceptor` (handled by `DefaultEventRequestHandler`)
- relay-core: `NostrWebSocketHandlerDispatcher` requires a `NostrRequestReader` (bean provided by the
  autoconfiguration, configured via `default-limit` and `max-limit-per-filter`) and a list of
  `RequestCompletedHandler`s (new interface, invoked after every message; `SubscriptionInterceptor` implements it)
- relay-base: `NostrRequestContext#setAuthentication` and `NostrWebSocketSession#getAuthentication/setAuthentication`
  are replaced by `getAuthentications`, `addAuthentication` and `clearAuthentication`;
  `NostrRequestContext#getAuthentication` returns the most recently authenticated principal
- relay-base: add `NostrRequestContext#getClosedSubscriptionIds` (implementations must provide it) and
  `NostrRequestContext#isSubscriptionClosed`
- relay-nip9: `Nip9Support#deleteAllByEventUris` takes the `created_at` of the deletion request
  (`Instant createdBeforeInclusive`)
- relay-nip42: `SimpleAuthenticationInterceptor` requires an `AuthenticationChallenger` (a custom bean replaces the
  default one)
- relay-core: `NostrSupport#findAll` must return events newest first, as clients expect (NIP-01)
- relay-nip42: `SimpleAuthRequestHandler` requires the (non-empty) relay hosts, and optionally takes the max timestamp
  offset and a `Clock`; the constructor without relay hosts is removed
- relay-nip1: add `Nip1Support#deleteAllByEventIds` (implementations must provide it); `ReplaceableEventInterceptor`
  deletes replaced versions in `postHandle`
- relay-core: `NostrRequestReader.MAX_SUBSCRIPTION_ID_LENGTH` is public
- relay-core: `SubscriptionInterceptor` adds subscriptions in `preHandle` (was `postHandle`) and is registered with the
  lowest precedence; interceptors refusing a `REQ` must respond with `CLOSED`
- relay-nip70: `ProtectedEventInterceptor` takes whether authentication (NIP-42) is supported; the no-arg constructor
  assumes it is not, i.e. rejects all protected events
- relay: interceptors registered by the autoconfiguration have an explicit order (validation 0, max filter count 10,
  NIP-42 100, NIP-70 200, event stream 250, NIP-9 300, NIP-1 replaceable events 400, NIP-40 expiring events 500,
  subscriptions last): events are passed on to subscribers (`postHandle` of `SimpleEventStreamSupport`) after the
  `postHandle` methods of NIP-9 and NIP-1 have been invoked
- relay-core: the `postHandle` methods of all interceptors are invoked, even if one of them throws (the first
  exception is rethrown afterwards): previously, a failing interceptor skipped the remaining ones (e.g. an event
  already stored and acknowledged was not passed on to subscribers)
- relay-example: search (NIP-50) is not supported anymore: `REQ`/`COUNT` messages with a `search` filter are refused
  with `CLOSED` (`SearchUnsupportedInterceptor`), NIP-50 is not advertised in `supported_nips`, and the full-text
  search table is dropped by migration V3. Removes the dependency on lingua (language detection) and
  `CustomPostgresDialect`: use hibernate's `PostgreSQLDialect`
- relay: messages of up to 512 KiB (`org.tbk.nostr.relay.max-message-length`, in characters) are accepted (was 8 KiB,
  i.e. e.g. large contact lists or long-form content were refused). Longer messages are refused with a response
  instead of the container closing the session (`1009`): `["OK", <id>, false, "invalid: Message is too large. ..."]`
  for `EVENT` messages (if the id can be read), `CLOSED` for `REQ`/`COUNT` messages, `NOTICE` otherwise. Messages
  are received in fragments (`NostrWebSocketHandlerDispatcher#supportsPartialMessages`)
- relay: idle sessions (nothing received from the client) are sent a ping after 30 seconds
  (`org.tbk.nostr.relay.ping-interval`) and closed after 60 seconds (`org.tbk.nostr.relay.idle-timeout`, close code
  `1001`), e.g. so that proxies do not close connections of idle subscriptions; `ping-interval: 0` disables both
- client: `NostrClientService#send` and `#auth` return `Mono<OkResponse>` (was `Mono<Void>`): the `OK` response of
  the relay; like `count`, they end with the new `ClientStoppedException` if the client stops first; `send`, `auth`
  and `close` also if issued after it stopped (its cause is the reason, if the client gave up or failed)
- client: `attachTo` and `subscribe` only emit responses of the subscription (`EVENT`, `EOSE`, `CLOSED`, `COUNT`); use
  `attach()` for `NOTICE`, `OK` and `AUTH`
- client: consumers falling more than `bufferSize` (default 4096) responses behind are terminated with
  `SlowConsumerException`; the subscription they consumed is closed and its other consumers are terminated too.
  Responses are delivered on `Schedulers.boundedElastic()` (configurable)
- client: cancelling the consumer of `subscribe` closes the subscription (sends `CLOSE`)
- client: all messages are sent asynchronously by one connection thread, in the order they are issued: `subscribe`,
  `close`, `send`, `auth` and `count` never block. If a message cannot be sent, its consumers end with the error
- client: `subscribeToEvents` and `attachToEvents` end with `SubscriptionClosedException` when the relay closes the
  subscription (`CLOSED`)
- client: `ReconnectOnClose` backs off exponentially (also when a connection is lost soon after reconnecting), resets
  after a connection has been stable for `maxDelay`, and adds jitter. Use one instance per client; `delay` must not
  exceed `maxDelay`

- client: subscribing with the id of an open subscription replaces it, like the relay does (NIP-01): the consumers of
  the replaced subscription complete

### Added
- relay-nip11: `RelayInfoDocumentCustomizer` beans change the relay information document
- plugin-api: experimental API for relay plugins (`nostr-relay-plugin-api`, and `nostr-relay-plugin-jdbc` for tables):
  decide which events are published and which messages are handled, handle commands, read stored events, and add to the
  relay information document (see `nostr-relay-plugins/readme.md`)
- plugin-jdbc: `PluginReads` reads the tables of plugins; on SQLite, without waiting for the store's writes
- plugin-pubkey-access: advertises `limitation.restricted_writes` (NIP-11) in `restricted` mode
- plugin-rate-limit: limits how many events and requests a client may send, per IP and optionally per logged-in pubkey;
  off unless enabled
- relay: `org.tbk.nostr.relay.trusted-port` opens a port on 127.0.0.1 for tools of the operator: plugins can tell its
  clients apart (`Client#isTrusted`), and they are not rate limited
- relay: `Refusals` refuses a request with the response its type requires, `InterceptorOrder` names the order of the
  interceptors, `AccessControlExemption` beans name events that must pass whatever the status of their author
- nostr-store: `EventStore#isVanished` tells whether an author has vanished
- relay: properties under `org.tbk.nostr.relay.plugin` are left to relay plugins
- relay-nip62: requests to vanish must be addressed to the relay (`org.tbk.nostr.relay.hosts`) or to all relays;
  enable with `org.tbk.nostr.nip62.enabled`. Deleting is up to the storage, e.g. `nostr-store`: the relay does not
  start if the store does not apply them (`org.tbk.nostr.store.apply-vanish-requests: false`)
- store: event store for relays and clients on postgres and sqlite (`nostr-store-core`, `nostr-store-postgres`,
  `nostr-store-sqlite`, `nostr-store-autoconfigure`, `nostr-store-starter`): binary ids, a single tag index,
  queries bounded by filter size, NIP-09/NIP-40/NIP-62 on ingest, records the relays an event was seen on if given,
  live delivery across processes on postgres (`LISTEN`/`NOTIFY`, on a connection with the settings of the pool, or
  opened by a `PostgresListenerConnections` bean; not of ephemeral events, which are not stored); migrates its tables (`nostr_store_*`) with its own flyway history
  (`nostr_store_schema_history`) on start, unless `org.tbk.nostr.store.initialize-schema: false`. The engine is taken
  from the datasource's connections (also a datasource without `spring.datasource.url`); other engines fail startup
- add modules 'nostr-autoconfigure' and 'nostr-starter': a `NostrTemplate` bean is created if
  `org.tbk.nostr.template.relay-uri` is configured
- relay-core: `SessionKeepAlive`; `NostrWebSocketHandlerDispatcher` constructor taking the max message length and a
  `SessionKeepAlive`
- relay-nip11: `limitation.max_message_length` is advertised
- relay: `org.tbk.nostr.relay.default-limit` property
- relay-nip40: `ExpiredEventValidator`
- relay-core: `SearchMatcher` matches events of live subscriptions against `search` queries (NIP-50): relays searching
  stored events can provide a bean interpreting queries like their storage (defaults to `SearchMatcher#simple`, i.e.
  `MoreFilters#matchesSearch`); `SimpleSubscriptionSupport(SearchMatcher)`
- relay-core: `SearchUnsupportedInterceptor` refuses `REQ`/`COUNT` messages with a `search` filter with `CLOSED`
  (opt-in, for relays not supporting NIP-50)
- nostr-core: `MoreFilters#matches` overloads taking a search matcher (invoked after all other conditions of a filter
  have matched), and `MoreFilters#matchesSearch`: the content must contain all words of the query (case insensitive),
  extensions (`include:`, `domain:`, `language:`, `sentiment:`, `nsfw:`) are ignored. `MoreFilters#matches(Event,
  Filter)` and `MoreFilters#matches(Event, List)` still ignore `search` (like go-nostr and nostr-tools)
- relay-nip42: `org.tbk.nostr.nip42.relay-hosts` property (required)
- nostr-nip11: `RelayInfoDocument#limitation` (`RelayInfoDocument.Limitation`)
- relay-base: `RequestCompletedHandler`
- client: `SubscriptionClosedException` (subscription id, reason and its machine-readable prefix)
- client: `NostrClientService#count` sends a `COUNT` request (NIP-45)
- client: `SimpleNostrClientService#builder` (adds `bufferSize`, `deliveryScheduler`); `SlowConsumerException`
- client: `SimpleNostrClientService.Builder#handshakeHeaders` (e.g. `User-Agent`, defaults to none)
- client: `SimpleNostrClientService.Builder#connectTimeout` (defaults to 60 seconds)
- client: `SimpleNostrClientService.Builder#heartbeatTimeout` (defaults to 20 seconds): a connection on which nothing
  arrives within it after a ping (e.g. a half-open connection or a blocked write) is closed as lost, and the
  `OnCloseHandler` is invoked; `disableHeartbeatTimeout` turns it off
- client: `SimpleNostrClientService.Builder#authenticator` and `Authenticator` (NIP-42): an event, count or
  subscription refused with `auth-required:` is sent once more after answering the latest challenge of the relay
  (`Authenticator.of(Signer)`, or empty to decline); also after a reconnect. Without a challenge yet, it waits up to
  5 seconds for one (relays may send it after the refusal), else the refusal is passed on. The `AUTH` is only sent on
  the connection of its challenge, and the latest challenge is answered once; consumers of all responses (`attach`)
  see the refusal right away
- client: `SimpleNostrClientService.Builder#shutdownTimeout` (defaults to 10 seconds)
- client: `ReconnectOnClose` takes an optional `maxAttempts` per lost connection (unlimited by default); then it
  calls the new `NostrClientService#giveUp`, which stops `SimpleNostrClientService`
- client: `SimpleNostrClientService.Builder#connectAttempts` retries connecting on start with exponential backoff and
  jitter, like `ReconnectOnClose` (defaults to one attempt)
- the relay is verified against a pinned revision of the NIPs (`.github/nips.env`, currently `8b67ed1` of
  2026-12-27): the compliance tests link the NIPs at this revision, and a weekly workflow (`nips.yml`) fails if any
  of the supported NIPs changed since
- relay-base: `NostrRequestContext#clearHandledEvent`: the handled event is not passed on to subscribers
- relay-example: migration V3 (postgres and sqlite) stores event ids and public keys as bytes (`bytea`/`blob`) instead
  of hex text, replaces the 52 single-letter tag indexes with a single one (postgres: `(name, substr(value0, 1, 256))`,
  sqlite: `(name, value0)`), serves the NIP-01 order from the feed indexes `(created_at DESC, id)`,
  `(kind, created_at DESC, id)` and `(pubkey, kind, created_at DESC, id)`, adds `event.purged_at` with partial indexes
  for purging, and drops the full-text search table `event_nip50_meta_info`. The tables are rewritten:
  the relay cannot serve requests while the migration runs, which takes a while for large databases
- relay-example: migration V4 (postgres and sqlite) copies `kind` and `created_at` of events to their tags and
  replaces the tag index with one of single-letter tags only, ordered like the results (sqlite:
  `(name, value0, created_at DESC, event_id, kind)`, postgres: `(name, substr(value0, 1, 256), created_at DESC,
  event_id, kind)`): filters with a single tag filter (and optionally kinds, `since`, `until`) read the newest
  matching tags from the index and look up only these events. Deleted or expired events are excluded afterwards, i.e.
  such filters might return fewer events than their limit
- relay-example: sqlite file databases use a separate pool of read-only connections for reads
  (`spring.datasource.reader.hikari.*`): reads are not blocked by writes anymore, writes still use a single connection;
  requires `journal_mode=WAL` (checked on startup)

### Fixed
- relay-nip11: `org.tbk.nostr.nip11.enabled` without `relay-info` no longer fails startup
- relay: `EVENT` and `AUTH` messages whose event id is not a 64-character lowercase hex string (e.g. uppercase or of
  another length) are refused with a `NOTICE` (uppercase ids were accepted, ids of other lengths sent back in `OK`)
- client: a slow consumer no longer stalls the connection: responses are routed to per-consumer bounded buffers, the
  thread reading from the websocket never blocks
- client: unreadable messages of the relay are skipped (they terminated all consumers of `attach()`) and logged at WARN
  once per connection
- client: `ReconnectOnClose` uses the configured `delay` and `maxDelay`
- client: `reconnect()` does not invoke the `OnCloseHandler` anymore (a single reconnect reconnected endlessly)
- client: a relay dropping every connection caused a reconnect storm. The `OnCloseHandler` is only invoked for
  established connections; custom handlers must retry when `reconnect` fails, like `ReconnectOnClose`
- client: results of `reconnect` are emitted on the delivery scheduler: code chained to them ran on the client's thread
  and could deadlock it
- client: stopping the client closes a connection opened by a reconnect in progress, and does not wait for a pending
  reconnect (which emits `false`)
- build: configuration metadata (`spring-configuration-metadata.json`, used by IDEs for completion and documentation)
  contains all properties: lombok runs before other annotation processors, i.e. the configuration processor sees the
  generated `@ConstructorBinding` constructors (previously only collection properties were listed)
- relay: events deleted right after they have been stored (NIP-09: a deletion request stored concurrently, NIP-01: a
  newer version stored concurrently) are not passed on to subscribers anymore
- relay-example: the expiration of an event (NIP-40) is stored together with the event: it was stored by a separate
  update afterwards, i.e. the event never expired if the update failed (after it had been acknowledged). Expirations
  beyond the range representable in milliseconds are clamped
- relay-example: only unique constraint violations are acknowledged as duplicates: other storage errors (e.g.
  strings containing NUL characters in postgres) were answered with `["OK", <id>, true, "duplicate: ..."]`, i.e.
  clients did not retry, although the event has not been stored
- relay-example: `since`/`until` values that cannot be represented as `Instant` are clamped when querying stored
  events (a huge `until` matches all events, a huge `since` none) instead of answering the `REQ` with
  `CLOSED "error: Internal error."`
- relay-core: messages are not sent concurrently to a websocket session anymore (e.g. a live event while the
  responses of a `REQ` are sent), which made Tomcat throw `IllegalStateException` (`TEXT_FULL_WRITING`), drop the
  live event and close the session. Messages of a session are sent one after another by a (virtual) sender thread
  per session: threads passing events on to subscribers are never blocked by slow clients. Clients that cannot keep
  up are disconnected (close code 1008 "Client is too slow."): if more than 4 MiB are buffered for them, or if no
  message could be sent within 30 seconds
- relay-core: large responses (e.g. many stored events of a `REQ`) are sent in batches while the message is handled
  (the handling thread waits while more than 1 MiB is buffered), instead of buffering all responses in memory till
  the message has been handled; other responses (e.g. `OK`) are still sent after all interceptors have been invoked
- client: a connection opened after its connect timed out is closed (it stayed open)
- client: `ReconnectOnClose` rejects a zero `delay`: doubling it never backed off
- client: a ping blocked on writing no longer blocks stopping: pings are sent by the connection thread, like all
  other messages
- client: stopping no longer waits for a pending connect (up to `connectTimeout`), on start or reconnect (except for
  resolving the host name of the relay)
- client: `SubscriptionClosedException` can be serialized
- relay-nip11: the relay information document is served if the application has a context path
- relay-nip42: a failing listener of the authentication event no longer answers a successful `AUTH` with a second,
  negative `OK`

### Changed
- nostr-core: `MoreEvents#verifySignature` rejects an invalid public key with `Invalid signature.` (or `Invalid id.`),
  not `Invalid public key.`
- relay-nip42: the challenge is sent before the `auth-required:` refusal, so that clients can authenticate right away
- client: stopping `SimpleNostrClientService` takes at most `shutdownTimeout`, which defaults to 10 seconds (it took up
  to 2 minutes)
- client: requests issued while the connection is lost wait for the reconnect (they failed, or threw): subscriptions
  are reopened first, then the other requests are sent in the order they were issued; `subscribe`, `attach`,
  `attachTo` and `count` only throw if the client is not running; held requests are dropped once their consumer is
  gone (e.g. timed out). When the client stops, waiting `send`, `auth` and `count` fail with `ClientStoppedException`,
  subscriptions complete
- client: `EVENT` and `COUNT` requests without an answer are sent again after a reconnect (relays answer an event
  they already have with `duplicate:`); an `AUTH` fails with the new `ConnectionLostException` when its connection
  is lost before the relay answered, or right away if that connection is already lost (it is never sent on another
  connection)

## [0.6.0] - 2026-09-09
### Changed
- upgrade: update spring-boot from v3.5.8 to v4.1.1
- upgrade: update spring-shell from v3.4.1 to v4.0.3
- upgrade: update nostr-proto from v0.4.0 to v0.5.0

## [0.5.0] - 2026-01-02
### Changed
- upgrade: update spring-boot from v3.4.4 to v3.5.8
- upgrade: update spring-shell from v3.4.0 to v3.4.1
- upgrade: update sqlite from v3.48.0.0 to v3.49.1.0
- upgrade: update jmolecules from v2023.2.1 to v2025.0.2
- upgrade: update lightning-kmp from v1.8.4 to v1.11.2
- upgrade: update bitcoin-kmp from v0.20.0 to v0.28.0
- upgrade: update secp256k1-kmp from v0.15.0 to v0.21.0
- upgrade: update spring-ai from v1.0.0-M5 to v1.1.0
- upgrade: update springdoc-openapi from v2.3.0 to v2.8.12
- upgrade: update nostr-proto from v0.2.0 to v0.4.0

## [0.4.0] - 2025-05-19
### Added
- nip44: Encrypted messages
- nip59: Gift Wrap

### Fixed
- fix: correctly handle events without tags in tag filter

## [0.3.0] - 2025-04-09
### Added
- plugin: allowlist from properties
- plugin: allowlist from database

### Changed
- upgrade: update spring-boot from v3.4.0 to v3.4.4
- upgrade: update spring-shell from v3.3.3 to v3.4.0

## [0.2.0] - 2025-01-24
### Breaking
- MoreEvents: rename method `eventId` to `calculateEventId`
- MoreIdentities: remove methods `fromHex` and `of`
- Nip40: remove method `getExpiration` (use `findExpiration`)
- externalize modules `nostr-proto` and `nostr-proto-json`

### Added
- Nip40: add methods `findExpiration` and `expire`

### Changed
- upgrade: update gradle from v8.7 to v8.12

## [0.1.0] - 2024-12-21
### Added
- nip25: Reactions
- nip30: Custom Emoji
- nip38: User Statuses

### Breaking
- nip40: rename method from `expiration` to `expirationTag`

### Changed
- upgrade: update spring-boot from v3.3.4 to v3.4.0

## [0.0.4] - 2024-12-05
### Added
- nip18: repost events
- nip19: encode/decode `nprofile`, `nevent`, `naddr`
- nip21: `nostr:` URI scheme
- nip65: Relay List Metadata
- persona: add new module `nostr-persona`
- NostrTemplate: ability to fetch relay list by author
- Default connection timeouts for `NostrTemplate` and `NostrClientService` implementations
- Validation of relay URL in standard tags
- Validation of 'k' tag
- Utility class with named kind constants

### Breaking
- RelayUri: change signature of method `of(String)` and rename to `parse`
- EventUri: change signature of method `fromString(String)` and rename to `parse`
- NostrClientService: change return value of method `subscribe`
- NostrClientService: add method `subscribeToEvents`
- nip19: move from `nostr-core` to module `nostr-nip19`
- nip19: rename method from `from*` to `decode*`
- nip19: rename methods from `to*` to `encode*`
- nip10: remove `tag` method from markers

## [0.0.3] - 2024-11-12
### Breaking
- NostrTemplate: change signature of method `sendPlain` and rename to `publishPlain`
- NostrClientService: change return value of method `attachTo`
- Nip9: change return type of method `kind` from `int` to `Kind`
- "parameterized replaceable" events are now called "addressable" events

### Added
- Ability to easily send auth event with `NostrTemplate`
- nip42: authentication of clients to relays

## [0.0.2] - 2024-11-01
### Added
- nip11: add icon field to relay document
- nip6: wrap identity in own class
- nip24: add bot property to metadata
- nip5: add nip05 and lud16 property to metadata
- nip42: add auth request/response to nostr-proto
- ability to send plain strings with `NostrTemplate`
- ability to customize error messages
- example(shell): add command `identity`
- example(shell): add command `persona`

### Breaking
- rename public event interceptor classes
- nip1: adhere to error message prefix

### Changed
- upgrade: update spring-boot from v3.2.1 to v3.3.4
- upgrade: update lightning-kmp from v1.7.3 to v1.8.4
- upgrade: update jmolecules-bom from v2023.1.3 to v2023.1.6

## [0.0.1] - 2024-04-25
### Added
- Initial release

[Unreleased]: https://github.com/theborakompanioni/nostr-spring-boot-starter/compare/0.7.0...HEAD
[0.7.0]: https://github.com/theborakompanioni/nostr-spring-boot-starter/compare/0.6.0...0.7.0
[0.6.0]: https://github.com/theborakompanioni/nostr-spring-boot-starter/compare/0.5.0...0.6.0
[0.5.0]: https://github.com/theborakompanioni/nostr-spring-boot-starter/compare/0.4.0...0.5.0
[0.4.0]: https://github.com/theborakompanioni/nostr-spring-boot-starter/compare/0.3.0...0.4.0
[0.3.0]: https://github.com/theborakompanioni/nostr-spring-boot-starter/compare/0.2.0...0.3.0
[0.2.0]: https://github.com/theborakompanioni/nostr-spring-boot-starter/compare/0.1.0...0.2.0
[0.1.0]: https://github.com/theborakompanioni/nostr-spring-boot-starter/compare/0.0.4...0.1.0
[0.0.4]: https://github.com/theborakompanioni/nostr-spring-boot-starter/compare/0.0.3...0.0.4
[0.0.3]: https://github.com/theborakompanioni/nostr-spring-boot-starter/compare/0.0.2...0.0.3
[0.0.2]: https://github.com/theborakompanioni/nostr-spring-boot-starter/compare/0.0.1...0.0.2
[0.0.1]: https://github.com/theborakompanioni/nostr-spring-boot-starter/releases/tag/0.0.1

