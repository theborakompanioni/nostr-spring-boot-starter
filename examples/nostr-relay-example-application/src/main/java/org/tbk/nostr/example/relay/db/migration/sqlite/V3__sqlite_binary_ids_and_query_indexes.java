package org.tbk.nostr.example.relay.db.migration.sqlite;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

import java.sql.Statement;
import java.util.List;

/**
 * Stores ids as bytes and aligns the indexes with the queries actually issued by the relay.
 *
 * <ul>
 *     <li>Event ids and public keys are stored as {@code blob} instead of hex encoded {@code text}: half the size in
 *     the tables and in every index containing them. Byte order equals the lexical order of the (lowercase) hex
 *     representation, i.e. the NIP-01 tie order is unaffected. Sqlite cannot change the type of a column, hence
 *     {@code event} and {@code event_tag} are rebuilt (which also drops all of their former indexes).</li>
 *     <li>The 52 single-letter tag indexes are replaced by a single index on {@code event_tag(name, value0)}. The
 *     former expression indexes (on {@code name = 'x'}) were effectively used as plain {@code value0} indexes, and
 *     every inserted tag had to update all 52 of them.</li>
 *     <li>The feed indexes {@code event(created_at DESC, id)}, {@code event(kind, created_at DESC, id)} and
 *     {@code event(pubkey, kind, created_at DESC, id)} serve the NIP-01 order (newest first, lowest id on ties) without
 *     a temporary b-tree for sorting.</li>
 *     <li>Adds column {@code event.purged_at} (set when the content of a deleted or expired event has been removed) and
 *     partial indexes to find purgeable events. Being partial, they only contain the (few) rows that are deleted or
 *     have an expiration and have not been purged yet.</li>
 *     <li>Drops the full-text search (NIP-50) table {@code event_nip50_meta_info}: the relay does not support search
 *     anymore.</li>
 * </ul>
 */
@Component
public class V3__sqlite_binary_ids_and_query_indexes extends BaseJavaMigration {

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
                // a virtual (fts5) table: dropping it drops its shadow tables, too
                "drop table if exists event_nip50_meta_info",
                """
                        create table event_new (
                            id blob NOT NULL PRIMARY KEY CHECK (length(id) = 32),
                            pubkey blob NOT NULL CHECK (length(pubkey) = 32),
                            kind integer NOT NULL,
                            created_at integer NOT NULL,
                            content text NOT NULL,
                            sig blob NOT NULL,
                            -- other metadata
                            first_seen_at integer NOT NULL,
                            deleted_at integer,
                            expires_at integer,
                            purged_at integer
                        ) STRICT, WITHOUT ROWID
                        """,
                """
                        insert into event_new (id, pubkey, kind, created_at, content, sig, first_seen_at, deleted_at, expires_at)
                        select unhex(id), unhex(pubkey), kind, created_at, content, sig, first_seen_at, deleted_at, expires_at
                        from event
                        """,
                """
                        create table event_tag_new (
                            event_id blob NOT NULL,
                            position integer NOT NULL,
                            name text NOT NULL,
                            value0 text NULL,
                            value1 text NULL,
                            value2 text NULL,
                            other_values text NULL,
                            FOREIGN KEY(event_id) REFERENCES event_new(id) ON DELETE CASCADE,
                            PRIMARY KEY (event_id, position)
                        ) STRICT, WITHOUT ROWID
                        """,
                """
                        insert into event_tag_new (event_id, position, name, value0, value1, value2, other_values)
                        select unhex(event_id), position, name, value0, value1, value2, other_values
                        from event_tag
                        """,
                // dropping the tables also drops their indexes
                "drop table event_tag",
                "drop table event",
                // references to the renamed table are updated (sqlite >= 3.26, unless `legacy_alter_table` is enabled)
                "alter table event_new rename to event",
                "alter table event_tag_new rename to event_tag",

                "create index idx_event_tag_name_value0 on event_tag (name, value0)",
                "create index idx_event_created_at_id on event (created_at desc, id)",
                "create index idx_event_kind_created_at_id on event (kind, created_at desc, id)",
                "create index idx_event_pubkey_kind_created_at_id on event (pubkey, kind, created_at desc, id)",
                "create index idx_event_deleted_at on event (deleted_at) where deleted_at is not null and purged_at is null",
                "create index idx_event_expires_at on event (expires_at) where expires_at is not null and purged_at is null"
        );
    }
}
