# nostr-relay-plugins

- [nostr-relay-plugin-allowlist](nostr-relay-plugin-allowlist/readme.md): only authors on a list may publish

## Writing a plugin

A plugin is a Spring autoconfiguration that adds beans to the relay. It is off unless
`org.tbk.nostr.relay.plugin.<name>.enabled: true`: adding the dependency alone changes nothing.

- Is the event well-formed? An `EventValidator`.
- Who may do what? A `RequestHandlerInterceptor` with `@Order(InterceptorOrder.ACCESS_CONTROL)`. It knows the
  authenticated keys of the client. Refuse with `Refusals.refuse(...)`. When refusing events because of their author, let
  those pass for which an `AccessControlExemption` bean applies, e.g. requests to vanish (NIP-62).
- What the relay advertises (NIP-11): a `RelayInfoDocumentCustomizer`.

### Tables

A plugin owns its tables, see `AllowlistSchema`:

- names start with `nostr_relay_plugin_<name>`
- migrated by an own Flyway with the history `nostr_relay_plugin_<name>_schema_history`, `baselineOnMigrate(true)` and
  `baselineVersion("0")`: without the latter, `V1` is skipped if the database has other tables
- one folder of scripts per database (postgres, sqlite) in the plugin's package; released scripts never change
- `database.initialize-schema` (default `true`) switches the migration off
- no references to tables of the store, of other plugins or of the application
- tables are read on startup: a missing one fails there, not on the first event

Do not query the database for every event: on SQLite, the datasource is the only writer connection of the store.
