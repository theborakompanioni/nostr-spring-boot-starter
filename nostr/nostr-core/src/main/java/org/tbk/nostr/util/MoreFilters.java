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
import java.util.function.BiPredicate;
import java.util.regex.Pattern;

public final class MoreFilters {
    private static final Descriptors.FieldDescriptor SINCE_FIELD = Filter.getDescriptor().findFieldByNumber(Filter.SINCE_FIELD_NUMBER);
    // NIP-50 extensions (`key:value`) - other tokens containing a colon (e.g. urls or `nostr:` uris) are search terms
    private static final Pattern SEARCH_EXTENSION_PATTERN = Pattern.compile("^(include|domain|language|sentiment|nsfw):\\S+$");
    private static final Descriptors.FieldDescriptor UNTIL_FIELD = Filter.getDescriptor().findFieldByNumber(Filter.UNTIL_FIELD_NUMBER);
    private static final BiPredicate<Event, String> IGNORE_SEARCH = (event, search) -> true;

    private MoreFilters() {
        throw new UnsupportedOperationException();
    }

    /**
     * Matches an event against filters, ignoring {@code search} queries (NIP-50): their interpretation is up to the
     * relay (like {@code Filter.Matches} of go-nostr and {@code matchFilter} of nostr-tools). Use
     * {@link #matches(Event, List, BiPredicate)} to match search queries, e.g. with {@link #matchesSearch}.
     *
     * @param event       an event
     * @param filtersList the filters, of which at least one must match
     * @return {@code true} if the event matches any of the filters
     */
    public static boolean matches(Event event, List<Filter> filtersList) {
        return matches(event, filtersList, IGNORE_SEARCH);
    }

    /**
     * Matches an event against a filter, ignoring {@code search} queries (NIP-50). See {@link #matches(Event, List)}.
     *
     * @param event  an event
     * @param filter a filter
     * @return {@code true} if the event matches the filter
     */
    public static boolean matches(Event event, Filter filter) {
        return matches(event, filter, IGNORE_SEARCH);
    }

    /**
     * Same as {@link #matches(Event, List)}, but matches {@code search} queries (NIP-50) with the given function.
     *
     * @param event         an event
     * @param filtersList   the filters, of which at least one must match
     * @param searchMatcher matches an event against a (non-empty) search query
     * @return {@code true} if the event matches any of the filters
     */
    public static boolean matches(Event event, List<Filter> filtersList, BiPredicate<? super Event, String> searchMatcher) {
        return filtersList.stream().anyMatch(it -> matches(event, it, searchMatcher));
    }

    /**
     * Same as {@link #matches(Event, Filter)}, but matches {@code search} queries (NIP-50) with the given function. It
     * is only invoked for filters with a non-empty {@code search} query, after all other conditions have matched.
     *
     * @param event         an event
     * @param filter        a filter
     * @param searchMatcher matches an event against a (non-empty) search query
     * @return {@code true} if the event matches the filter
     */
    public static boolean matches(Event event, Filter filter, BiPredicate<? super Event, String> searchMatcher) {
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
        // last: matching a search query is (usually) the most expensive condition
        if (!filter.getSearch().isEmpty() && !searchMatcher.test(event, filter.getSearch())) {
            return false;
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
