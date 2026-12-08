package org.tbk.nostr.example.relay.db.migration.postgres;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

import java.sql.Connection;

/**
 * Aligns the feed indexes with the order required by NIP-01: events are returned by {@code created_at} descending and,
 * on ties, by {@code id} ascending ("the event with the lowest id (first in lexical order) should be first").
 *
 * <p>Replaces {@code event(created_at)}, {@code event(kind, created_at)} and {@code event(pubkey, kind, created_at)}
 * with {@code event(created_at DESC, id)}, {@code event(kind, created_at DESC, id)} and
 * {@code event(pubkey, kind, created_at DESC, id)}, so that the newest events (optionally of given kinds and/or
 * authors) can still be read in index order, without an (incremental) sort.
 *
 * <p>Indexes are created and dropped concurrently (i.e. outside a transaction), so that writes are not blocked.
 */
@Component
public class V6__postgresql_tie_order_indexes extends BaseJavaMigration {

    @Override
    public boolean canExecuteInTransaction() {
        return false;
    }

    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();

        // create the new indexes first: queries can use them as soon as the former indexes are gone
        ConcurrentIndexes.create(connection, "idx_event_created_at_id", "ON event (created_at DESC, id)");
        ConcurrentIndexes.create(connection, "idx_event_kind_created_at_id", "ON event (kind, created_at DESC, id)");
        ConcurrentIndexes.create(connection, "idx_event_pubkey_kind_created_at_id", "ON event (pubkey, kind, created_at DESC, id)");

        ConcurrentIndexes.drop(connection, "idx_event_created_at");
        ConcurrentIndexes.drop(connection, "idx_event_kind_created_at");
        ConcurrentIndexes.drop(connection, "idx_event_pubkey_kind_created_at");
    }
}
