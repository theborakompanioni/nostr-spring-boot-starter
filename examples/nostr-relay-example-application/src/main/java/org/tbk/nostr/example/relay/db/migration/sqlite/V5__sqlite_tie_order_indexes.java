package org.tbk.nostr.example.relay.db.migration.sqlite;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

import java.sql.PreparedStatement;
import java.util.List;

/**
 * Aligns the feed indexes with the order required by NIP-01: events are returned by {@code created_at} descending and,
 * on ties, by {@code id} ascending ("the event with the lowest id (first in lexical order) should be first").
 *
 * <p>Replaces {@code event(created_at)}, {@code event(kind, created_at)} and {@code event(pubkey, kind, created_at)}
 * with {@code event(created_at DESC, id)}, {@code event(kind, created_at DESC, id)} and
 * {@code event(pubkey, kind, created_at DESC, id)}, so that the newest events (optionally of given kinds and/or
 * authors) can still be read in index order, without a temporary b-tree for sorting.
 */
@Component
public class V5__sqlite_tie_order_indexes extends BaseJavaMigration {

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
                "create index if not exists idx_event_created_at_id ON event (created_at DESC, id)",
                "create index if not exists idx_event_kind_created_at_id ON event (kind, created_at DESC, id)",
                "create index if not exists idx_event_pubkey_kind_created_at_id ON event (pubkey, kind, created_at DESC, id)",
                "drop index if exists idx_event_created_at",
                "drop index if exists idx_event_kind_created_at",
                "drop index if exists idx_event_pubkey_kind_created_at"
        );
    }
}
