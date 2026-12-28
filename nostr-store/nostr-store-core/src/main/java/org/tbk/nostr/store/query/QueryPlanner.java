package org.tbk.nostr.store.query;

import com.google.protobuf.ByteString;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.TagFilter;
import org.tbk.nostr.store.UnsupportedFilterException;
import org.tbk.nostr.store.codec.Kinds;
import org.tbk.nostr.store.codec.TagKeys;
import org.tbk.nostr.store.spi.RangeQuery.Driver;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Picks the driving index of a filter by fixed rules (not by statistics), so that the cost of a query is bounded by
 * the filter: number of ranges × limit.
 */
public final class QueryPlanner {
    private static final QueryPlan EMPTY = new QueryPlan.Empty();

    private final int maxLimit;
    private final int defaultLimit;
    private final int maxRanges;

    public QueryPlanner(int maxLimit, int defaultLimit, int maxRanges) {
        this.maxLimit = maxLimit;
        this.defaultLimit = defaultLimit;
        this.maxRanges = maxRanges;
    }

    /**
     * @throws UnsupportedFilterException if the filter is refused
     */
    public QueryPlan plan(Filter filter) {
        if (!filter.getSearch().isEmpty()) {
            throw new UnsupportedFilterException("Search is not supported.");
        }
        int limit = filter.hasLimit() ? Math.min(filter.getLimit(), maxLimit) : defaultLimit;
        if (limit <= 0) {
            return EMPTY;
        }
        // timestamps are unsigned: values beyond the signed range match nothing (since) or everything (until)
        if (filter.hasSince() && filter.getSince() < 0) {
            return EMPTY;
        }
        long since = filter.hasSince() ? filter.getSince() : 0;
        long until = filter.hasUntil() && filter.getUntil() >= 0 ? filter.getUntil() : Long.MAX_VALUE;
        if (since > until) {
            return EMPTY;
        }

        // 1. an empty list matches nothing
        List<Integer> kinds = null;
        if (filter.hasKinds()) {
            Set<Integer> distinct = new TreeSet<>();
            for (int kind : filter.getKinds().getValuesList()) {
                if (kind >= 0 && kind <= Kinds.MAX) {
                    distinct.add(kind);
                }
            }
            if (distinct.isEmpty()) {
                return EMPTY;
            }
            kinds = List.copyOf(distinct);
        }
        List<byte[]> authors = null;
        if (filter.hasAuthors()) {
            authors = distinct32(filter.getAuthors().getValuesList());
            if (authors.isEmpty()) {
                return EMPTY;
            }
        }
        List<List<byte[]>> tags = new ArrayList<>(filter.getTagsCount());
        for (TagFilter tagFilter : filter.getTagsList()) {
            if (!TagKeys.isIndexedName(tagFilter.getName())) {
                throw new UnsupportedFilterException("Tag filters must be a single letter (a-z, A-Z).");
            }
            List<byte[]> keys = tagKeys(tagFilter);
            if (keys.isEmpty()) {
                return EMPTY;
            }
            tags.add(keys);
        }

        // 2. ids: point lookups
        if (filter.hasIds()) {
            List<byte[]> ids = distinct32(filter.getIds().getValuesList());
            if (ids.isEmpty()) {
                return EMPTY;
            }
            requireRanges(ids.size());
            return new QueryPlan.Ids(ids, filter, limit);
        }

        // 3. tags: drive from the tag filter with the fewest values, probe the others
        if (!tags.isEmpty()) {
            int driver = 0;
            for (int i = 1; i < tags.size(); i++) {
                if (tags.get(i).size() < tags.get(driver).size()) {
                    driver = i;
                }
            }
            List<byte[]> keys = tags.remove(driver);
            requireRanges((long) keys.size() * (kinds == null ? 1 : kinds.size()));
            return new QueryPlan.Ranges(Driver.TAG, keys, kinds, since, until, limit, List.copyOf(tags), authors);
        }

        // 4. authors
        if (authors != null) {
            requireRanges((long) authors.size() * (kinds == null ? 1 : kinds.size()));
            return new QueryPlan.Ranges(Driver.AUTHOR, authors, kinds, since, until, limit, List.of(), null);
        }

        // 5. kinds
        if (kinds != null) {
            requireRanges(kinds.size());
            return new QueryPlan.Ranges(Driver.KIND, List.of(), kinds, since, until, limit, List.of(), null);
        }

        // 6. time
        return new QueryPlan.Ranges(Driver.TIME, List.of(), null, since, until, limit, List.of(), null);
    }

    /**
     * @throws UnsupportedFilterException if a filter needs more ranges than allowed
     */
    private void requireRanges(long ranges) {
        if (ranges > maxRanges) {
            throw new UnsupportedFilterException("Filter is too broad: %d index ranges (at most %d).".formatted(ranges, maxRanges));
        }
    }

    private static List<byte[]> tagKeys(TagFilter tagFilter) {
        char letter = tagFilter.getName().charAt(0);
        List<byte[]> keys = new ArrayList<>(tagFilter.getValuesCount());
        Set<String> seen = new LinkedHashSet<>(tagFilter.getValuesList());
        for (String value : seen) {
            keys.add(TagKeys.tagKey(letter, value));
        }
        return keys;
    }

    private static List<byte[]> distinct32(List<ByteString> values) {
        List<byte[]> distinct = new ArrayList<>(values.size());
        Set<ByteBuffer> seen = new LinkedHashSet<>();
        for (ByteString value : values) {
            // other lengths cannot match a stored event
            if (value.size() == 32 && seen.add(value.asReadOnlyByteBuffer())) {
                distinct.add(value.toByteArray());
            }
        }
        return distinct;
    }
}
