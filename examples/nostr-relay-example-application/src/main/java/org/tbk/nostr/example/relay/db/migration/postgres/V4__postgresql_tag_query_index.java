package org.tbk.nostr.example.relay.db.migration.postgres;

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
 *     <li>The tag index is ordered like the results ({@code created_at desc, event_id}) and contains {@code kind} (a key column:
 *     tags of other kinds are skipped within the index): the newest matching tags are read from the index, only these events are looked up.</li>
 *     <li>Only single-letter tags are indexed (NIP-01): filters on other tags are refused.</li>
 * </ul>
 */
@Component
public class V4__postgresql_tag_query_index extends BaseJavaMigration {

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
                "alter table event_tag add column kind integer, add column created_at bigint",
                "update event_tag t set kind = e.kind, created_at = e.created_at from event e where e.id = t.event_id",
                "alter table event_tag alter column kind set not null, alter column created_at set not null",
                "drop index idx_event_tag_name_value0_prefix",
                // must match the expressions rendered by `TagValuePrefixFunctionContributor` and the tag queries
                // (`length(name) = 1`, see EventEntitySpecifications)
                "create index idx_event_tag_name_value0_prefix_created_at"
                + " on event_tag (name, substr(value0, 1, 256), created_at desc, event_id, kind) where length(name) = 1"
        );
    }
}
