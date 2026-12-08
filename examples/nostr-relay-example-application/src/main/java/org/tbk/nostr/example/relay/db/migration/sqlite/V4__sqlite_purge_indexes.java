package org.tbk.nostr.example.relay.db.migration.sqlite;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

import java.sql.PreparedStatement;
import java.util.List;

/**
 * Prepares purging deleted and expired events:
 * <ul>
 *     <li>Adds column {@code event.purged_at}: set when the content of an event has been removed.</li>
 *     <li>Adds partial indexes on {@code event(deleted_at)} and {@code event(expires_at)}, so that purgeable events
 *     can be found without scanning the whole table. Being partial, the indexes only contain the (few) rows that are
 *     actually deleted or have an expiration (and have not been purged yet), and are not updated on most inserts.</li>
 * </ul>
 */
@Component
public class V4__sqlite_purge_indexes extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        for (String sql : sql()) {
            try (PreparedStatement statement = context.getConnection().prepareStatement(sql)) {
                statement.execute();
            }
        }
    }

    private List<String> sql() {
        return List.of(
                "alter table event add column purged_at integer",
                "create index if not exists idx_event_deleted_at ON event (deleted_at) WHERE deleted_at IS NOT NULL AND purged_at IS NULL",
                "create index if not exists idx_event_expires_at ON event (expires_at) WHERE expires_at IS NOT NULL AND purged_at IS NULL"
        );
    }
}
