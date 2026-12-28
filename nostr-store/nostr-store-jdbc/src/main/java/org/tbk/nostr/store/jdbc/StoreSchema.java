package org.tbk.nostr.store.jdbc;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.tbk.nostr.store.StoreException;

import javax.sql.DataSource;

/**
 * Migrates the schema of a store with its own flyway history ({@value #HISTORY_TABLE}).
 */
public final class StoreSchema {
    public static final String HISTORY_TABLE = "nostr_store_schema_history";

    private StoreSchema() {
        throw new UnsupportedOperationException();
    }

    /**
     * Applies the pending migrations found at the location.
     *
     * @param location a flyway location, e.g. {@code classpath:org/tbk/nostr/store/migration/sqlite}
     */
    public static void migrate(DataSource dataSource, String location) {
        try {
            Flyway.configure(StoreSchema.class.getClassLoader())
                    .dataSource(dataSource)
                    .locations(location)
                    .table(HISTORY_TABLE)
                    // other tables (the application's) may exist: start a new history below the first version
                    .baselineOnMigrate(true)
                    .baselineVersion("0")
                    .load()
                    .migrate();
        } catch (FlywayException e) {
            throw new StoreException("Could not migrate the schema (" + HISTORY_TABLE + "): " + e.getMessage(), e);
        }
    }
}
