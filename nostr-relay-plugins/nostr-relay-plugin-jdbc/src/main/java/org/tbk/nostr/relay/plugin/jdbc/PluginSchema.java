package org.tbk.nostr.relay.plugin.jdbc;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.tbk.nostr.relay.plugin.Experimental;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.regex.Pattern;

/**
 * Migrates the tables of plugins with flyway. Each plugin has its own history, beside the one of the application.
 */
@Experimental
public final class PluginSchema {

    // at most 23 characters: postgres cuts names after 63, and the longest of the history has 40 more
    private static final Pattern NAME = Pattern.compile("[a-z][a-z0-9_]{0,22}");

    private PluginSchema() {
        throw new UnsupportedOperationException();
    }

    /**
     * Applies the pending migrations of a plugin for the database of the datasource: postgres or sqlite.
     *
     * @param name   the name of the plugin, e.g. {@code my_plugin}, at most 23 characters: its tables should start with
     *               {@code nostr_relay_plugin_my_plugin}, its history is {@code nostr_relay_plugin_my_plugin_schema_history}
     * @param plugin a class of the plugin: the scripts are in {@code migration/postgres} and {@code migration/sqlite}
     *               beside it
     * @throws IllegalStateException if the migration fails, or the database is not supported
     */
    public static void migrate(DataSource dataSource, String name, Class<?> plugin) {
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Name of plugin must match %s: '%s'".formatted(NAME, name));
        }
        String historyTable = "nostr_relay_plugin_%s_schema_history".formatted(name);
        try {
            Flyway.configure(plugin.getClassLoader())
                    .dataSource(dataSource)
                    .locations("classpath:%s/migration/%s".formatted(plugin.getPackageName().replace('.', '/'), databaseOf(dataSource)))
                    .table(historyTable)
                    // other tables (the application's) may exist: start a new history below the first version
                    .baselineOnMigrate(true)
                    .baselineVersion("0")
                    .load()
                    .migrate();
        } catch (FlywayException | SQLException e) {
            throw new IllegalStateException("Could not migrate the tables of a plugin (%s): %s".formatted(historyTable, e.getMessage()), e);
        }
    }

    private static String databaseOf(DataSource dataSource) throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            String product = connection.getMetaData().getDatabaseProductName();
            return switch (product) {
                case "SQLite" -> "sqlite";
                case "PostgreSQL" -> "postgres";
                default -> throw new IllegalStateException("Plugins support postgres and sqlite, not: " + product);
            };
        }
    }
}
