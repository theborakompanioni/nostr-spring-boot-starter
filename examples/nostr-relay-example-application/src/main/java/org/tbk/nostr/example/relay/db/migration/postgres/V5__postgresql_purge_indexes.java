package org.tbk.nostr.example.relay.db.migration.postgres;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.sql.Statement;

/**
 * Prepares purging deleted and expired events:
 * <ul>
 *     <li>Adds column {@code event.purged_at}: set when the content of an event has been removed.</li>
 *     <li>Adds partial indexes on {@code event(deleted_at)} and {@code event(expires_at)}, so that purgeable events
 *     can be found without scanning the whole table. Being partial, the indexes only contain the (few) rows that are
 *     actually deleted or have an expiration (and have not been purged yet), and are not updated on most inserts.</li>
 * </ul>
 *
 * <p>Indexes are created concurrently (i.e. outside a transaction), so that writes are not blocked.
 */
@Component
public class V5__postgresql_purge_indexes extends BaseJavaMigration {

    @Override
    public boolean canExecuteInTransaction() {
        return false;
    }

    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();
        // adding a nullable column without default only changes the catalog (no table rewrite)
        try (Statement statement = connection.createStatement()) {
            statement.execute("alter table event add column if not exists purged_at bigint");
        }
        ConcurrentIndexes.create(connection, "idx_event_deleted_at", "ON event (deleted_at) WHERE deleted_at IS NOT NULL AND purged_at IS NULL");
        ConcurrentIndexes.create(connection, "idx_event_expires_at", "ON event (expires_at) WHERE expires_at IS NOT NULL AND purged_at IS NULL");
    }
}
