package org.tbk.nostr.example.relay.db.migration.sqlite;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

import java.sql.Statement;
import java.util.List;

/**
 * Lets tag queries find the newest matching events from the tag index alone.
 *
 * <ul>
 *     <li>{@code event_tag} gets the {@code kind} and {@code created_at} of its event (both immutable).</li>
 *     <li>The tag index is ordered like the results ({@code created_at desc, event_id}) and contains {@code kind}: the
 *     newest matching tags are read from the index, only these events are looked up.</li>
 *     <li>Only single-letter tags are indexed (NIP-01): filters on other tags are refused.</li>
 * </ul>
 */
@Component
public class V4__sqlite_tag_query_index extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        try (Statement statement = context.getConnection().createStatement()) {
            for (String sql : sql()) {
                statement.execute(sql);
            }
        }
    }

    private static List<String> sql() {
        return List.of(
                // sqlite adds NOT NULL columns with a default only; new tags are always inserted with both values
                "alter table event_tag add column kind integer NOT NULL DEFAULT 0",
                "alter table event_tag add column created_at integer NOT NULL DEFAULT 0",
                "update event_tag set kind = e.kind, created_at = e.created_at from event e where e.id = event_tag.event_id",
                "drop index idx_event_tag_name_value0",
                // queries must contain `length(name) = 1` literally (see EventEntitySpecifications)
                "create index idx_event_tag_name_value0_created_at"
                + " on event_tag (name, value0, created_at desc, event_id, kind) where length(name) = 1"
        );
    }
}
