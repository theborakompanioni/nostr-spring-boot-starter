package org.tbk.nostr.example.relay.db.migration.postgres;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

import java.sql.Statement;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Stores ids as bytes and aligns the indexes with the queries actually issued by the relay.
 *
 * <ul>
 *     <li>Event ids and public keys are stored as {@code bytea} instead of hex encoded {@code text}: half the size in
 *     the tables and in every index containing them, compared byte by byte instead of by collation. Byte order equals
 *     the lexical order of the (lowercase) hex representation, i.e. the NIP-01 tie order is unaffected.</li>
 *     <li>The 52 single-letter tag indexes are replaced by a single index on
 *     {@code event_tag(name, substr(value0, 1, 256))}. The partial indexes ({@code WHERE name = 'x'}) could not be
 *     used by generic plans of prepared statements (the tag name is a bound parameter), and every inserted tag had to
 *     update all 52 of them. A prefix of the value is indexed, as btree entries are limited to ~2.7kb: events with
 *     larger tag values would be rejected otherwise.</li>
 *     <li>The feed indexes {@code event(created_at DESC, id)}, {@code event(kind, created_at DESC, id)} and
 *     {@code event(pubkey, kind, created_at DESC, id)} serve the NIP-01 order (newest first, lowest id on ties) without
 *     sorting.</li>
 *     <li>Adds column {@code event.purged_at} (set when the content of a deleted or expired event has been removed) and
 *     partial indexes to find purgeable events. Being partial, they only contain the (few) rows that are deleted or
 *     have an expiration and have not been purged yet.</li>
 *     <li>The tsvector of {@code event_nip50_meta_info} is computed in a BEFORE INSERT trigger: the former AFTER INSERT
 *     trigger updated the inserted row, i.e. every insert wrote two row versions.</li>
 * </ul>
 *
 * <p>Runs in a single transaction: changing the column types rewrites the tables (and their indexes) while holding an
 * exclusive lock, i.e. reads and writes of the tables wait until the migration has finished.
 */
@Component
public class V3__postgresql_binary_ids_and_query_indexes extends BaseJavaMigration {

    @Override
    public void migrate(Context context) throws Exception {
        try (Statement statement = context.getConnection().createStatement()) {
            for (String sql : sql()) {
                statement.execute(sql);
            }
        }
    }

    private static List<String> sql() {
        String abc = "abcdefghijklmnopqrstuvwxyz";
        // dropped first, so that they are not rebuilt when the column types are changed
        Stream<String> dropIndexes = Stream.concat(
                Stream.concat(
                        Stream.of(abc.split("")).map(it -> "idx_event_tag_lower_" + it),
                        // created unquoted, i.e. folded to lowercase by postgres
                        Stream.of(abc.split("")).map(it -> "idx_event_tag_upper_" + it.toLowerCase(Locale.ROOT))
                ),
                Stream.of("idx_event_pubkey_kind_created_at")
        ).map("drop index if exists %s"::formatted);

        Stream<String> binaryIds = Stream.of(
                "alter table event_tag drop constraint event_tag_event_id_fkey",
                "alter table event_nip50_meta_info drop constraint event_nip50_meta_info_event_id_fkey",
                """
                        alter table event
                            alter column id type bytea using decode(id, 'hex'),
                            alter column pubkey type bytea using decode(pubkey, 'hex'),
                            add column purged_at bigint,
                            add constraint event_id_length check (octet_length(id) = 32),
                            add constraint event_pubkey_length check (octet_length(pubkey) = 32)
                        """,
                "alter table event_tag alter column event_id type bytea using decode(event_id, 'hex')",
                "alter table event_nip50_meta_info alter column event_id type bytea using decode(event_id, 'hex')",
                """
                        alter table event_tag add constraint event_tag_event_id_fkey
                            foreign key (event_id) references event (id) on delete cascade
                        """,
                """
                        alter table event_nip50_meta_info add constraint event_nip50_meta_info_event_id_fkey
                            foreign key (event_id) references event (id) on delete cascade
                        """
        );

        Stream<String> createIndexes = Stream.of(
                // must match the expression rendered by `TagValuePrefixFunctionContributor`
                "create index idx_event_tag_name_value0_prefix on event_tag (name, substr(value0, 1, 256))",
                "create index idx_event_created_at_id on event (created_at desc, id)",
                "create index idx_event_kind_created_at_id on event (kind, created_at desc, id)",
                "create index idx_event_pubkey_kind_created_at_id on event (pubkey, kind, created_at desc, id)",
                "create index idx_event_deleted_at on event (deleted_at) where deleted_at is not null and purged_at is null",
                "create index idx_event_expires_at on event (expires_at) where expires_at is not null and purged_at is null"
        );

        Stream<String> nip50BeforeInsertTrigger = Stream.of(
                "drop trigger if exists after_insert_event_nip50_meta_info_trigger on event_nip50_meta_info",
                """
                        create or replace function update_event_nip50_meta_info_tsvector()
                            returns trigger as $$
                            begin
                                new.event_nip50_meta_info := to_tsvector(new.postgres_ts_config_cfgname::regconfig, coalesce(new.searchable_content, ''));
                                -- reset searchable_content to save disk space
                                new.searchable_content := '';
                                return new;
                            end;
                            $$ language plpgsql
                        """,
                """
                        create trigger before_insert_event_nip50_meta_info_trigger
                            before insert on event_nip50_meta_info
                            for each row
                            execute function update_event_nip50_meta_info_tsvector()
                        """
        );

        return Stream.of(dropIndexes, binaryIds, createIndexes, nip50BeforeInsertTrigger)
                .flatMap(it -> it)
                .toList();
    }
}
