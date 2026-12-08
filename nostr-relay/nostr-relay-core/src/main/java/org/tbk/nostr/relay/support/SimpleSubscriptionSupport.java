package org.tbk.nostr.relay.support;

import lombok.extern.slf4j.Slf4j;
import org.tbk.nostr.base.SubscriptionId;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.relay.NostrWebSocketSession;
import org.tbk.nostr.relay.SubscriptionSupport;
import org.tbk.nostr.util.MoreFilters;
import reactor.core.publisher.Flux;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
public class SimpleSubscriptionSupport implements SubscriptionSupport {

    // a single (nested) map keeps both lookups consistent: subscriptions of a session are added and removed atomically,
    // and a REQ with an already existing subscription id replaces the former subscription (instead of adding a duplicate).
    private final Map<NostrWebSocketSession.SessionId, Map<SubscriptionId, SessionSubscription>> subscriptions = new ConcurrentHashMap<>();

    @Override
    public void removeAll(NostrWebSocketSession.SessionId sessionId) {
        Map<SubscriptionId, SessionSubscription> removed = subscriptions.remove(sessionId);
        if (removed != null) {
            log.debug("Removing {} active subscriptions after websocket closed: {}", removed.size(), sessionId);
        }
    }

    @Override
    public void remove(SubscriptionKey key) {
        subscriptions.computeIfPresent(key.sessionId(), (sessionId, sessionSubscriptions) -> {
            sessionSubscriptions.remove(key.subscriptionId());
            return sessionSubscriptions.isEmpty() ? null : sessionSubscriptions;
        });
    }

    @Override
    public void add(SubscriptionKey key, SessionSubscription subscription) {
        subscriptions.compute(key.sessionId(), (sessionId, sessionSubscriptions) -> {
            Map<SubscriptionId, SessionSubscription> result = sessionSubscriptions != null
                    ? sessionSubscriptions
                    : new ConcurrentHashMap<>();
            result.put(key.subscriptionId(), subscription);
            return result;
        });
    }

    @Override
    public Flux<SessionSubscription> findMatching(Event event) {
        return Flux.defer(() -> Flux.fromStream(subscriptions.values().stream()
                .flatMap(it -> it.values().stream())
                .filter(it -> MoreFilters.matches(event, it.request().getFiltersList()))));
    }
}
