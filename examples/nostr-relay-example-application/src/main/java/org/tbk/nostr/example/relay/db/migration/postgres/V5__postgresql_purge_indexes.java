package org.tbk.nostr.example.relay.db.migration.postgres;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

import java.sql.PreparedStatement;
import java.util.List;

/**
 * Adds partial indexes on {@code event(deleted_at)} and {@code event(expires_at)}, so that deleted and expired events
 * can be found (and purged) without scanning the whole table. Being partial, the indexes only contain the (few) rows
 * that are actually deleted or have an expiration, and do not need to be updated on most inserts.
 */
@Component
public class V5__postgresql_purge_indexes extends BaseJavaMigration {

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
                "create index if not exists idx_event_deleted_at ON event (deleted_at) WHERE deleted_at IS NOT NULL",
                "create index if not exists idx_event_expires_at ON event (expires_at) WHERE expires_at IS NOT NULL"
        );
    }
}
