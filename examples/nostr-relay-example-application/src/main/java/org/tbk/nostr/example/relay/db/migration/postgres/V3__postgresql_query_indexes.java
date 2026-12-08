package org.tbk.nostr.example.relay.db.migration.postgres;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.stereotype.Component;

import java.sql.Connection;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

/**
 * Aligns the indexes with the queries actually issued by the relay.
 *
 * <p>Changes:
 * <ul>
 *     <li>Replaces the 52 single-letter tag indexes with a single index on {@code event_tag(name, md5(value0))}.
 *     The former partial indexes (with {@code WHERE name = 'x'}) cannot be used by generic plans of
 *     prepared statements (as the tag name is a bound parameter), and every inserted tag had to update all 52 of them.
 *     The md5 of the value is indexed (instead of the value itself), as btree entries are limited to ~2.7kb: events
 *     with larger tag values would be rejected otherwise. A hash index has no such limit, but degrades on inserts
 *     of frequently repeated values (e.g. popular pubkeys or hashtags), as these end up in a single bucket.</li>
 *     <li>Adds {@code event(created_at)} and {@code event(kind, created_at)}, so that the newest events (optionally
 *     of given kinds) can be read in index order, instead of scanning and sorting the whole table.</li>
 * </ul>
 *
 * <p>Indexes are created and dropped concurrently (i.e. outside a transaction), so that writes are not blocked
 * while the indexes of existing (possibly large) tables are being built.
 */
@Component
public class V3__postgresql_query_indexes extends BaseJavaMigration {

    @Override
    public boolean canExecuteInTransaction() {
        return false;
    }

    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();

        String abc = "abcdefghijklmnopqrstuvwxyz";
        List<String> singleLetterTagIndexes = Stream.concat(
                Stream.of(abc.toLowerCase(Locale.US).split("")),
                Stream.of(abc.toUpperCase(Locale.US).split(""))
        ).map(it -> "idx_event_tag_%s_%s".formatted(Character.isUpperCase(it.charAt(0)) ? "upper" : "lower", it)).toList();

        // create the new indexes first: queries can use them as soon as the former indexes are gone
        ConcurrentIndexes.create(connection, "idx_event_tag_name_md5_value0", "ON event_tag (name, md5(value0))");
        ConcurrentIndexes.create(connection, "idx_event_created_at", "ON event (created_at)");
        ConcurrentIndexes.create(connection, "idx_event_kind_created_at", "ON event (kind, created_at)");

        for (String indexName : singleLetterTagIndexes) {
            ConcurrentIndexes.drop(connection, indexName);
        }
    }
}
