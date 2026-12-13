package org.tbk.nostr.relay.support;

import com.google.protobuf.ByteString;
import lombok.extern.slf4j.Slf4j;
import org.tbk.nostr.base.SubscriptionId;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.ReqRequest;
import org.tbk.nostr.proto.TagFilter;
import org.tbk.nostr.proto.TagValue;
import org.tbk.nostr.relay.NostrWebSocketSession;
import org.tbk.nostr.relay.SearchMatcher;
import org.tbk.nostr.relay.SubscriptionSupport;
import org.tbk.nostr.util.MoreFilters;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps subscriptions in memory and finds the subscriptions matching an event via an inverted index.
 *
 * <p>Every filter of a subscription is indexed by a single (most selective) attribute: its ids, otherwise its
 * authors, otherwise the values of its first tag filter, otherwise its kinds. Filters without any of these
 * (e.g. only "since"/"until") are indexed as "matches all". An event can only match a filter if it has the
 * attribute value the filter is indexed by, hence only subscriptions found via the attribute values of an event
 * must be checked (with {@link MoreFilters#matches(Event, List, java.util.function.BiPredicate)}), instead of all
 * subscriptions. Search queries (NIP-50) are matched with the given {@link SearchMatcher}.
 */
@Slf4j
public class SimpleSubscriptionSupport implements SubscriptionSupport {

    sealed interface IndexKey {
        IndexKey ALL = new All();

        record All() implements IndexKey {
        }

        record Id(ByteString id) implements IndexKey {
        }

        record Author(ByteString pubkey) implements IndexKey {
        }

        record Tag(String name, String value) implements IndexKey {
        }

        record Kind(int kind) implements IndexKey {
        }
    }

    private final SearchMatcher searchMatcher;

    /**
     * Creates a subscription support matching search queries (NIP-50) with {@link SearchMatcher#simple()}.
     */
    public SimpleSubscriptionSupport() {
        this(SearchMatcher.simple());
    }

    /**
     * @param searchMatcher matches events against search queries (NIP-50) of subscriptions
     */
    public SimpleSubscriptionSupport(SearchMatcher searchMatcher) {
        this.searchMatcher = Objects.requireNonNull(searchMatcher);
    }

    // a single (nested) map keeps both lookups consistent: subscriptions of a session are added and removed atomically,
    // and a REQ with an already existing subscription id replaces the former subscription (instead of adding a duplicate).
    // all modifications of the index are done while holding the lock of the session entry, i.e. they are serialized
    // per session.
    private final Map<NostrWebSocketSession.SessionId, Map<SubscriptionId, SessionSubscription>> subscriptions = new ConcurrentHashMap<>();

    private final Map<IndexKey, Set<SubscriptionKey>> index = new ConcurrentHashMap<>();

    // sessions that have been closed recently (session id -> time of closing in nanos): a REQ might still be handled
    // while its session is being closed. Subscriptions of closed sessions must not be added after `removeAll`.
    // Note: `NostrWebSocketSession#isOpen` cannot be relied upon, as the session might still report to be open while
    // the close handlers are invoked (e.g. tomcat sets its state to "closed" only after they have been called).
    private final Map<NostrWebSocketSession.SessionId, Long> closedSessions = new ConcurrentHashMap<>();

    private static final long CLOSED_SESSION_RETENTION_NANOS = Duration.ofMinutes(5).toNanos();

    @Override
    public void removeAll(NostrWebSocketSession.SessionId sessionId) {
        long now = System.nanoTime();
        closedSessions.values().removeIf(closedAt -> now - closedAt > CLOSED_SESSION_RETENTION_NANOS);
        // must be marked as closed before removing its subscriptions (see `add`)
        closedSessions.put(sessionId, now);

        subscriptions.computeIfPresent(sessionId, (id, sessionSubscriptions) -> {
            log.debug("Removing {} active subscriptions after websocket closed: {}", sessionSubscriptions.size(), sessionId);
            sessionSubscriptions.forEach((subscriptionId, subscription) ->
                    removeFromIndex(indexKeys(subscription.request()), new SubscriptionKey(sessionId, subscriptionId)));
            return null;
        });
    }

    @Override
    public void remove(SubscriptionKey key) {
        subscriptions.computeIfPresent(key.sessionId(), (sessionId, sessionSubscriptions) -> {
            SessionSubscription removed = sessionSubscriptions.remove(key.subscriptionId());
            if (removed != null) {
                removeFromIndex(indexKeys(removed.request()), key);
            }
            return sessionSubscriptions.isEmpty() ? null : sessionSubscriptions;
        });
    }

    @Override
    public void add(SubscriptionKey key, SessionSubscription subscription) {
        subscriptions.compute(key.sessionId(), (sessionId, sessionSubscriptions) -> {
            // checked while holding the lock of the session entry: either `removeAll` has not removed the
            // subscriptions of the session yet (and will remove this one), or the session is already marked as closed.
            if (closedSessions.containsKey(sessionId)) {
                return sessionSubscriptions;
            }
            Map<SubscriptionId, SessionSubscription> result = sessionSubscriptions != null
                    ? sessionSubscriptions
                    : new ConcurrentHashMap<>();

            // index first, then publish the subscription, then remove index entries only needed by the replaced
            // subscription: a concurrent lookup always finds the current subscription by at least one of its keys.
            Set<IndexKey> indexKeys = indexKeys(subscription.request());
            addToIndex(indexKeys, key);

            SessionSubscription replaced = result.put(key.subscriptionId(), subscription);
            if (replaced != null) {
                Set<IndexKey> obsoleteIndexKeys = indexKeys(replaced.request());
                obsoleteIndexKeys.removeAll(indexKeys);
                removeFromIndex(obsoleteIndexKeys, key);
            }
            return result;
        });

        // additional safeguard, e.g. for sessions closed longer than the retention period of closed session markers
        if (!subscription.session().isOpen()) {
            removeAll(key.sessionId());
        }
    }

    @Override
    public Flux<SessionSubscription> findMatching(Event event) {
        return Flux.defer(() -> Flux.fromIterable(findCandidates(event))
                .mapNotNull(this::get)
                .filter(it -> MoreFilters.matches(event, it.request().getFiltersList(), this::matchesSearch)));
    }

    /**
     * A failing search matcher must not prevent the event from being passed on to other subscriptions: e.g. a matcher
     * parsing queries with the syntax of the storage might throw on a malformed query of a single client (whose
     * subscription would be a candidate for every event, if it contains a search-only filter).
     */
    private boolean matchesSearch(Event event, String search) {
        try {
            return searchMatcher.matches(event, search);
        } catch (RuntimeException e) {
            log.debug("Error while matching event against search query: {}", e.getMessage());
            return false;
        }
    }

    private Set<SubscriptionKey> findCandidates(Event event) {
        Set<SubscriptionKey> candidates = new HashSet<>();
        for (IndexKey indexKey : indexKeys(event)) {
            Set<SubscriptionKey> keys = index.get(indexKey);
            if (keys != null) {
                candidates.addAll(keys);
            }
        }
        return candidates;
    }

    private SessionSubscription get(SubscriptionKey key) {
        Map<SubscriptionId, SessionSubscription> sessionSubscriptions = subscriptions.get(key.sessionId());
        return sessionSubscriptions == null ? null : sessionSubscriptions.get(key.subscriptionId());
    }

    // visible for testing
    int indexSize() {
        return index.size();
    }

    // visible for testing
    int candidateCount(Event event) {
        return findCandidates(event).size();
    }

    private void addToIndex(Collection<IndexKey> indexKeys, SubscriptionKey key) {
        for (IndexKey indexKey : indexKeys) {
            index.compute(indexKey, (k, keys) -> {
                Set<SubscriptionKey> result = keys != null ? keys : ConcurrentHashMap.newKeySet();
                result.add(key);
                return result;
            });
        }
    }

    private void removeFromIndex(Collection<IndexKey> indexKeys, SubscriptionKey key) {
        for (IndexKey indexKey : indexKeys) {
            index.computeIfPresent(indexKey, (k, keys) -> {
                keys.remove(key);
                return keys.isEmpty() ? null : keys;
            });
        }
    }

    private static Set<IndexKey> indexKeys(Event event) {
        Set<IndexKey> keys = new HashSet<>();
        keys.add(IndexKey.ALL);
        keys.add(new IndexKey.Id(event.getId()));
        keys.add(new IndexKey.Author(event.getPubkey()));
        keys.add(new IndexKey.Kind(event.getKind()));
        for (TagValue tag : event.getTagsList()) {
            if (tag.getValuesCount() > 0) {
                keys.add(new IndexKey.Tag(tag.getName(), tag.getValues(0)));
            }
        }
        return keys;
    }

    private static Set<IndexKey> indexKeys(ReqRequest request) {
        Set<IndexKey> keys = new HashSet<>();
        for (Filter filter : request.getFiltersList()) {
            keys.addAll(indexKeys(filter));
        }
        return keys;
    }

    private static List<IndexKey> indexKeys(Filter filter) {
        if (filter.getIds().getValuesCount() > 0) {
            return filter.getIds().getValuesList().stream().<IndexKey>map(IndexKey.Id::new).toList();
        }
        if (filter.getAuthors().getValuesCount() > 0) {
            return filter.getAuthors().getValuesList().stream().<IndexKey>map(IndexKey.Author::new).toList();
        }
        for (TagFilter tagFilter : filter.getTagsList()) {
            if (tagFilter.getValuesCount() > 0) {
                return tagFilter.getValuesList().stream()
                        .<IndexKey>map(value -> new IndexKey.Tag(tagFilter.getName(), value))
                        .toList();
            }
        }
        if (filter.getKinds().getValuesCount() > 0) {
            return filter.getKinds().getValuesList().stream().<IndexKey>map(IndexKey.Kind::new).toList();
        }
        return List.of(IndexKey.ALL);
    }
}
