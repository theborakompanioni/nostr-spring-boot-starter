package org.tbk.nostr.relay;

import org.tbk.nostr.proto.Event;
import org.tbk.nostr.util.MoreFilters;

/**
 * Matches events against {@code search} queries (NIP-50) of live subscriptions.
 *
 * <p>Stored events are searched by the {@link NostrSupport} implementation (e.g. with full-text search capabilities of
 * a database), events passed on to live subscriptions are matched in memory with this function instead. Relays should
 * provide an implementation interpreting queries the same way as their storage, so that a subscription receives the
 * same events, regardless of whether they have been stored before or after the subscription has been created.
 *
 * <p>Only invoked for filters with a non-empty {@code search} query, after all other conditions of the filter have
 * matched. Implementations must be thread-safe, fast and non-blocking: they are invoked synchronously for every event
 * passed on to subscribers. Exceptions are treated as "no match" by {@code SimpleSubscriptionSupport}.
 *
 * <p>Used by {@code SimpleSubscriptionSupport} only: a custom {@link SubscriptionSupport} must match search queries on
 * its own. Relays not supporting search should refuse search queries instead, see
 * {@link org.tbk.nostr.relay.interceptor.SearchUnsupportedInterceptor}.
 */
@FunctionalInterface
public interface SearchMatcher {

    /**
     * A simple interpretation of search queries: the content of the event must contain all words of the query
     * (ignoring case), extensions ({@code key:value} pairs) are ignored. See {@link MoreFilters#matchesSearch}.
     *
     * @return the default search matcher
     */
    static SearchMatcher simple() {
        return MoreFilters::matchesSearch;
    }

    /**
     * @param event  an event
     * @param search a non-empty search query
     * @return {@code true} if the event matches the search query
     */
    boolean matches(Event event, String search);
}
