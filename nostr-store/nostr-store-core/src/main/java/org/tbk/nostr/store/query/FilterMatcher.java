package org.tbk.nostr.store.query;

import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.TagFilter;
import org.tbk.nostr.proto.TagValue;
import org.tbk.nostr.store.StoredEvent;
import org.tbk.nostr.store.codec.EventCodec;

import java.util.List;

/**
 * Checks the conditions of a filter on a fetched event (used for lookups by id).
 */
public final class FilterMatcher {

    private FilterMatcher() {
        throw new UnsupportedOperationException();
    }

    /**
     * Matches everything but {@code ids}, {@code limit} and {@code search}.
     */
    public static boolean matches(StoredEvent event, Filter filter) {
        if (filter.hasKinds() && !filter.getKinds().getValuesList().contains(event.kind())) {
            return false;
        }
        if (filter.hasSince() && (filter.getSince() < 0 || event.createdAt() < filter.getSince())) {
            return false;
        }
        if (filter.hasUntil() && filter.getUntil() >= 0 && event.createdAt() > filter.getUntil()) {
            return false;
        }
        if (filter.hasAuthors() && filter.getAuthors().getValuesList().stream()
                .noneMatch(it -> it.size() == 32 && java.util.Arrays.equals(it.toByteArray(), event.pubkey()))) {
            return false;
        }
        if (filter.getTagsCount() > 0) {
            List<TagValue> tags = EventCodec.parseTags(event.tagsJson());
            for (TagFilter tagFilter : filter.getTagsList()) {
                boolean any = tags.stream().anyMatch(it -> it.getValuesCount() > 0
                                                           && it.getName().equals(tagFilter.getName())
                                                           && tagFilter.getValuesList().contains(it.getValues(0)));
                if (!any) {
                    return false;
                }
            }
        }
        return true;
    }
}
