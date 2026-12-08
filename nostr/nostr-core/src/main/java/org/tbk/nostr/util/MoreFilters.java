package org.tbk.nostr.util;

import com.google.protobuf.Descriptors;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.EventOrBuilder;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.TagFilter;
import org.tbk.nostr.proto.TagValue;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

public final class MoreFilters {
    private static final Descriptors.FieldDescriptor SINCE_FIELD = Filter.getDescriptor().findFieldByNumber(Filter.SINCE_FIELD_NUMBER);
    // NIP-50 extensions (`key:value`) - other tokens containing a colon (e.g. urls or `nostr:` uris) are search terms
    private static final Pattern SEARCH_EXTENSION_PATTERN = Pattern.compile("^(include|domain|language|sentiment|nsfw):\\S+$");
    private static final Descriptors.FieldDescriptor UNTIL_FIELD = Filter.getDescriptor().findFieldByNumber(Filter.UNTIL_FIELD_NUMBER);

    private MoreFilters() {
        throw new UnsupportedOperationException();
    }

    public static boolean matches(Event event, List<Filter> filtersList) {
        return filtersList.stream().anyMatch(it -> matches(event, it));
    }

    public static boolean matches(Event event, Filter filter) {
        if (filter.getKindsCount() > 0 && !filter.getKindsList().contains(event.getKind())) {
            return false;
        }
        if (filter.hasField(SINCE_FIELD) && event.getCreatedAt() < filter.getSince()) {
            return false;
        }
        if (filter.hasField(UNTIL_FIELD) && event.getCreatedAt() > filter.getUntil()) {
            return false;
        }
        if (filter.getIdsCount() > 0 && !filter.getIdsList().contains(event.getId())) {
            return false;
        }
        if (filter.getAuthorsCount() > 0 && !filter.getAuthorsList().contains(event.getPubkey())) {
            return false;
        }
        if (!filter.getSearch().isEmpty() && !matchesSearch(event, filter.getSearch())) {
            return false;
        }
        if (filter.getTagsCount() > 0) {
            for (TagFilter filterTag : filter.getTagsList()) {
                List<TagValue> eventTags = MoreTags.findByName(event, filterTag.getName());
                Optional<String> any = eventTags.stream()
                        .filter(it -> it.getValuesCount() > 0)
                        .map(it -> it.getValues(0))
                        .filter(it -> filterTag.getValuesList().contains(it))
                        .findAny();

                if (any.isEmpty()) {
                    return false;
                }
            }
        }

        return true;
    }

    /**
     * A simple interpretation of a NIP-50 search query: the content of the event must contain all words of the query
     * (ignoring case). Extensions ({@code key:value} pairs) are ignored.
     *
     * <p>Relays may interpret queries differently (e.g. with full-text search capabilities of a database). This method
     * is meant for matching events that cannot be queried that way, e.g. events of live subscriptions.
     *
     * @param event  an event
     * @param search a NIP-50 search query
     * @return {@code true} if the event matches the search query
     */
    public static boolean matchesSearch(EventOrBuilder event, String search) {
        List<String> words = Arrays.stream(search.toLowerCase(Locale.ROOT).split("\\s+"))
                .filter(it -> !it.isEmpty())
                .filter(it -> !SEARCH_EXTENSION_PATTERN.matcher(it).matches())
                .toList();

        String content = event.getContent().toLowerCase(Locale.ROOT);
        return words.stream().allMatch(content::contains);
    }
}
