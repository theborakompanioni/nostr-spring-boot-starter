package org.tbk.nostr.store.query;

import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.store.spi.Range;
import org.tbk.nostr.store.spi.RangeQuery.Driver;

import java.util.ArrayList;
import java.util.List;

/**
 * How a single filter is answered.
 */
public sealed interface QueryPlan {

    /**
     * The filter matches nothing, e.g. because of an empty list.
     */
    record Empty() implements QueryPlan {
    }

    /**
     * Point lookups by id; all other conditions of the filter are checked on the fetched events.
     */
    record Ids(List<byte[]> ids, Filter filter, int limit) implements QueryPlan {
    }

    /**
     * Ranges of one ordering index.
     *
     * @param keys      the driver values: authors or tag keys; empty for {@link Driver#KIND} and {@link Driver#TIME}
     * @param kinds     {@code null} if the filter names no kinds: they are enumerated per key before the ranges are read
     * @param tagProbes further tag filters, probed in the tag index
     * @param authors   authors checked on the event ({@link Driver#TAG} only), or {@code null}
     */
    record Ranges(Driver driver,
                  List<byte[]> keys,
                  List<Integer> kinds,
                  long since,
                  long until,
                  int limit,
                  List<List<byte[]>> tagProbes,
                  List<byte[]> authors) implements QueryPlan {

        public boolean needsKindEnumeration() {
            return kinds == null && (driver == Driver.AUTHOR || driver == Driver.TAG);
        }

        /**
         * The ranges of the plan, if they do not depend on the stored data.
         */
        public List<Range> ranges() {
            if (needsKindEnumeration()) {
                throw new IllegalStateException("Kinds must be enumerated first");
            }
            List<Range> ranges = new ArrayList<>();
            switch (driver) {
                case AUTHOR, TAG -> {
                    for (byte[] key : keys) {
                        for (int kind : kinds) {
                            ranges.add(new Range(key, kind));
                        }
                    }
                }
                case KIND -> kinds.forEach(kind -> ranges.add(new Range(null, kind)));
                case TIME -> {
                }
                default -> throw new IllegalStateException();
            }
            return ranges;
        }
    }
}
