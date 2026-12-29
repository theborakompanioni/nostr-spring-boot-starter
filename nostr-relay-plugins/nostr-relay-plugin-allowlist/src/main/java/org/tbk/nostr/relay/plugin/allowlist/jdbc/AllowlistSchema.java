package org.tbk.nostr.relay.plugin.allowlist.jdbc;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * Migrates the table of the database allowlist with its own flyway history ({@value #HISTORY_TABLE}).
 */
public final class AllowlistSchema {
    public static final String HISTORY_TABLE = "nostr_relay_plugin_allowlist_schema_history";
    private static final String SQLITE = "classpath:org/tbk/nostr/relay/plugin/allowlist/migration/sqlite";
    private static final String POSTGRES = "classpath:org/tbk/nostr/relay/plugin/allowlist/migration/postgres";

    private AllowlistSchema() {
        throw new UnsupportedOperationException();
    }

    /**
     * Applies the pending migrations for the database of the datasource: postgres or sqlite.
     */
    public static void migrate(DataSource dataSource) {
        try {
            Flyway.configure(AllowlistSchema.class.getClassLoader())
                    .dataSource(dataSource)
                    .locations(location(dataSource))
                    .table(HISTORY_TABLE)
                    // other tables (the application's) may exist: start a new history below the first version
                    .baselineOnMigrate(true)
                    .baselineVersion("0")
                    .load()
                    .migrate();
        } catch (FlywayException | SQLException e) {
            throw new IllegalStateException("Could not migrate the allowlist (" + HISTORY_TABLE + "): " + e.getMessage(), e);
        }
    }

    private static String location(DataSource dataSource) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            String product = connection.getMetaData().getDatabaseProductName();
            return switch (product) {
                case "SQLite" -> SQLITE;
                case "PostgreSQL" -> POSTGRES;
                default -> throw new IllegalStateException("The allowlist supports postgres and sqlite, not: " + product);
            };
        }
    }
}
