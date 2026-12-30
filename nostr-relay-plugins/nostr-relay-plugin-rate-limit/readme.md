# nostr-relay-plugin-rate-limit

Limits how many events and requests a client may send. Off unless `enabled: true`.

```yaml
org.tbk.nostr.relay:
  trusted-port: 8081          # for your own tools: reachable from this machine only; off unless set

org.tbk.nostr.relay.plugin.rate-limit:
  enabled: true
  events-per-ip:              # these are the defaults
    per-minute: 30
    burst: 60
  requests-per-ip:            # REQ, COUNT and AUTH
    per-minute: 60
    burst: 200
  events-per-pubkey:          # off unless set: needs both values, these are examples
    per-minute: 60
    burst: 120
```

Everything but `enabled` is optional. If one value of a limit is missing, it has its default (`events-per-pubkey` has
none: it needs both). Values below 1 fail startup.

## What counts

- A client has `burst` messages at once, and gets `per-minute` more a minute, evenly spread. A message refused by the
  limit of its IP does not count.
- `EVENT` counts for the IP and for every pubkey the client logged in with (NIP-42), if `events-per-pubkey` is set.
- `REQ`, `COUNT` and `AUTH` count as requests of the IP. `CLOSE` and messages that cannot be read are not counted.
- The IP always counts: anyone can log in with a new pubkey. IPv4 counts per address, IPv6 per /64.
- Refused events are answered with `rate-limited: too many events, slow down.`, requests with
  `rate-limited: too many requests, slow down.`
- Counts are in memory: they are gone after a restart, and several relays count on their own. Per limit, the counts of
  at most 100,000 clients are kept: the least recently used is forgotten.

## Behind a proxy or Tor

- Behind a proxy, set up forwarded headers (see [Client address behind a proxy](../readme.md#client-address-behind-a-proxy)).
  Otherwise all clients share the limit of the proxy.
- The forwarded address must be a plain IP, without a port. All clients whose address cannot be read (e.g. `unknown`)
  share one limit, and a warning is logged once.
- All users of an onion service (e.g. with `tor-spring-boot-starter`, which publishes `server.port`) arrive as localhost
  and share one limit. Raise the limits for a busy one; this raises them for every other IP, too. Limiting who may publish
  (pubkey access) with login required, and `events-per-pubkey`, tells users apart.
- Without a proxy, leave forwarded headers off: Tor can connect to the relay directly.
- With an onion service and forwarded headers, Tor must connect to the proxy, not to the relay, and the proxy must replace
  the header, not append to it. Otherwise, onion users choose their address, and escape every limit per IP.
- Tor exits are IPs like any other. Raise the limits if many users share one: mobile networks, offices, bots.
- Localhost is limited like any other address. The first refusal of it is logged as a warning.

## Trusted port

Your own tools are not limited if they use the trusted port: `ws://127.0.0.1:<trusted-port>`. The relay serves the same
there as on its main port, and listens on this machine only: in a container, it is reachable from inside the container
only. Never let Tor or a proxy forward to it.

It speaks plain `ws://`, also if the main port uses TLS: settings of the main connector (e.g. `server.ssl`,
`server.tomcat.max-connections`) do not apply to it.

Only clients that connect to this port from a loopback address are trusted (`Client#isTrusted`): forwarded headers cannot
make a client trusted.
