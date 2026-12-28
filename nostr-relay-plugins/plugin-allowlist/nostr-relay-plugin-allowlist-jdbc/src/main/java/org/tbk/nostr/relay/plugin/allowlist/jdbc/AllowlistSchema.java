package org.tbk.nostr.relay.plugin.allowlist.jdbc;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;

import javax.sql.DataSource;

/**
 * Migrates the table of the database allowlist with its own flyway history ({@value #HISTORY_TABLE}).
 */
public final class AllowlistSchema {
    public static final String HISTORY_TABLE = "nostr_relay_plugin_allowlist_schema_history";
    public static final String SQLITE = "classpath:org/tbk/nostr/relay/plugin/allowlist/migration/sqlite";
    public static final String POSTGRES = "classpath:org/tbk/nostr/relay/plugin/allowlist/migration/postgres";

    private AllowlistSchema() {
        throw new UnsupportedOperationException();
    }

    /**
     * Applies the pending migrations found at the location ({@link #SQLITE} or {@link #POSTGRES}).
     */
    public static void migrate(DataSource dataSource, String location) {
        try {
            Flyway.configure(AllowlistSchema.class.getClassLoader())
                    .dataSource(dataSource)
                    .locations(location)
                    .table(HISTORY_TABLE)
                    // other tables (the application's) may exist: start a new history below the first version
                    .baselineOnMigrate(true)
                    .baselineVersion("0")
                    .load()
                    .migrate();
        } catch (FlywayException e) {
            throw new IllegalStateException("Could not migrate the allowlist (" + HISTORY_TABLE + "): " + e.getMessage(), e);
        }
    }
}
