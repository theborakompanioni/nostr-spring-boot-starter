package org.tbk.nostr.store.spi;

import java.util.List;

/**
 * A set of ranges read newest-first from one index, merged and cut at {@code limit}.
 *
 * @param ranges    the ranges; ignored for {@link Driver#TIME}
 * @param since     lower bound of {@code created_at}, inclusive
 * @param until     upper bound of {@code created_at}, inclusive
 * @param tagProbes further tag filters ({@link Driver#TAG} only): an event needs one key of each list
 * @param authors   authors the events must have ({@link Driver#TAG} only), or {@code null}
 * @param now       events expired at this time are left out
 */
public record RangeQuery(Driver driver,
                         List<Range> ranges,
                         long since,
                         long until,
                         int limit,
                         List<List<byte[]>> tagProbes,
                         List<byte[]> authors,
                         long now,
                         long deadlineNanos) {

    public enum Driver {
        AUTHOR, TAG, KIND, TIME
    }

    public boolean hasResiduals() {
        return !tagProbes.isEmpty() || authors != null;
    }
}
