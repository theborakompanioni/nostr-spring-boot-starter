package org.tbk.nostr.store.config;

import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.migration.Context;
import org.flywaydb.core.api.migration.JavaMigration;
import org.tbk.nostr.store.jdbc.JdbcSchema;
import org.tbk.nostr.store.spi.StoreDialect;

/**
 * Creates the schema of the store as one version of the application's flyway history.
 */
public final class NostrStoreMigration implements JavaMigration {
    private final MigrationVersion version;
    private final StoreDialect dialect;
    private final boolean clientMode;

    public NostrStoreMigration(String version, StoreDialect dialect, boolean clientMode) {
        this.version = MigrationVersion.fromVersion(version);
        this.dialect = dialect;
        this.clientMode = clientMode;
    }

    @Override
    public MigrationVersion getVersion() {
        return version;
    }

    @Override
    public String getDescription() {
        return "nostr store";
    }

    @Override
    public Integer getChecksum() {
        return null;
    }

    @Override
    public boolean canExecuteInTransaction() {
        return true;
    }

    @Override
    public void migrate(Context context) throws Exception {
        JdbcSchema.create(context.getConnection(), dialect, clientMode);
    }
}
