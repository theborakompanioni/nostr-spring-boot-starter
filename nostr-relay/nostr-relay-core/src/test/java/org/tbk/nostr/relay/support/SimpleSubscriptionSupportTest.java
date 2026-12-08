package org.tbk.nostr.relay.support;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.base.SubscriptionId;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.ReqRequest;
import org.tbk.nostr.relay.NostrWebSocketSession;
import org.tbk.nostr.relay.SubscriptionSupport.SessionSubscription;
import org.tbk.nostr.relay.SubscriptionSupport.SubscriptionKey;

import java.util.List;
import java.util.stream.IntStream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.mock;

class SimpleSubscriptionSupportTest {

    private static final Event KIND_1_EVENT = Event.newBuilder().setKind(1).build();

    private final SimpleSubscriptionSupport sut = new SimpleSubscriptionSupport();

    private static SessionSubscription subscription(String subscriptionId, int kind) {
        return new SessionSubscription(mock(NostrWebSocketSession.class), ReqRequest.newBuilder()
                .setId(subscriptionId)
                .addFilters(Filter.newBuilder().addKinds(kind).build())
                .build());
    }

    private static SubscriptionKey key(String sessionId, String subscriptionId) {
        return new SubscriptionKey(new NostrWebSocketSession.SessionId(sessionId), SubscriptionId.of(subscriptionId));
    }

    private List<SessionSubscription> findMatching(Event event) {
        return sut.findMatching(event).collectList().block();
    }

    @Test
    void itShouldFindMatchingSubscriptions() {
        SessionSubscription matching0 = subscription("sub0", 1);
        SessionSubscription matching1 = subscription("sub0", 1);
        SessionSubscription nonMatching = subscription("sub1", 2);

        sut.add(key("session0", "sub0"), matching0);
        sut.add(key("session1", "sub0"), matching1);
        sut.add(key("session0", "sub1"), nonMatching);

        assertThat(findMatching(KIND_1_EVENT), containsInAnyOrder(matching0, matching1));
    }

    @Test
    void itShouldReplaceSubscriptionWithSameId() {
        SessionSubscription first = subscription("sub0", 1);
        SessionSubscription second = subscription("sub0", 1);

        sut.add(key("session0", "sub0"), first);
        IntStream.range(0, 10).forEach(i -> sut.add(key("session0", "sub0"), subscription("sub0", 1)));
        sut.add(key("session0", "sub0"), second);

        assertThat(findMatching(KIND_1_EVENT), contains(second));

        sut.remove(key("session0", "sub0"));
        assertThat(findMatching(KIND_1_EVENT), is(empty()));
    }

    @Test
    void itShouldRemoveSingleSubscription() {
        SessionSubscription sub0 = subscription("sub0", 1);
        SessionSubscription sub1 = subscription("sub1", 1);

        sut.add(key("session0", "sub0"), sub0);
        sut.add(key("session0", "sub1"), sub1);

        sut.remove(key("session0", "sub0"));
        assertThat(findMatching(KIND_1_EVENT), contains(sub1));

        // removing unknown keys is a no-op
        sut.remove(key("session0", "unknown"));
        sut.remove(key("unknown", "sub1"));
        assertThat(findMatching(KIND_1_EVENT), contains(sub1));
    }

    @Test
    void itShouldRemoveAllSubscriptionsOfSession() {
        SessionSubscription other = subscription("sub0", 1);

        sut.add(key("session0", "sub0"), subscription("sub0", 1));
        sut.add(key("session0", "sub1"), subscription("sub1", 1));
        sut.add(key("session1", "sub0"), other);

        sut.removeAll(new NostrWebSocketSession.SessionId("session0"));
        assertThat(findMatching(KIND_1_EVENT), contains(other));

        // removing an unknown session is a no-op
        sut.removeAll(new NostrWebSocketSession.SessionId("unknown"));
        assertThat(findMatching(KIND_1_EVENT), contains(other));
    }
}
