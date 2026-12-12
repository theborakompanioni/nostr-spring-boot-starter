package org.tbk.nostr.relay.support;

import com.google.protobuf.ByteString;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.base.SubscriptionId;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.IdList;
import org.tbk.nostr.proto.KindList;
import org.tbk.nostr.proto.ReqRequest;
import org.tbk.nostr.proto.TagFilter;
import org.tbk.nostr.proto.TagValue;
import org.tbk.nostr.relay.NostrWebSocketSession;
import org.tbk.nostr.relay.SearchMatcher;
import org.tbk.nostr.relay.SubscriptionSupport.SessionSubscription;
import org.tbk.nostr.relay.SubscriptionSupport.SubscriptionKey;

import java.util.List;
import java.util.Random;
import java.util.stream.IntStream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SimpleSubscriptionSupportTest {

    private static final Random RANDOM = new Random(21);

    private static final Event KIND_1_EVENT = Event.newBuilder().setKind(1).build();

    private final SimpleSubscriptionSupport sut = new SimpleSubscriptionSupport();

    private static NostrWebSocketSession openSession() {
        NostrWebSocketSession session = mock(NostrWebSocketSession.class);
        when(session.isOpen()).thenReturn(true);
        return session;
    }

    private static SessionSubscription subscription(String subscriptionId, int kind) {
        return subscription(subscriptionId, Filter.newBuilder().setKinds(KindList.newBuilder().addValues(kind)).build());
    }

    private static SessionSubscription subscription(String subscriptionId, Filter... filters) {
        return new SessionSubscription(openSession(), ReqRequest.newBuilder()
                .setId(subscriptionId)
                .addAllFilters(List.of(filters))
                .build());
    }

    private static ByteString randomBytes32() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return ByteString.copyFrom(bytes);
    }

    private static TagValue tag(String name, String... values) {
        return TagValue.newBuilder().setName(name).addAllValues(List.of(values)).build();
    }

    private static TagFilter tagFilter(String name, String... values) {
        return TagFilter.newBuilder().setName(name).addAllValues(List.of(values)).build();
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
    void itShouldMatchSearchWithDefaultSearchMatcher() {
        SessionSubscription matching = subscription("sub0", Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1)).setSearch("orange").build());
        SessionSubscription nonMatching = subscription("sub1", Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1)).setSearch("apple").build());
        sut.add(key("session0", "sub0"), matching);
        sut.add(key("session0", "sub1"), nonMatching);

        assertThat(findMatching(KIND_1_EVENT.toBuilder().setContent("I like Orange juice").build()), contains(matching));
    }

    @Test
    void itShouldMatchSearchWithGivenSearchMatcher() {
        // e.g. a relay that matches search queries like its storage (stemming "thinking" to "think")
        SearchMatcher stemming = (event, search) -> event.getContent().contains(search.replace("thinking", "think"));
        SimpleSubscriptionSupport support = new SimpleSubscriptionSupport(stemming);

        SessionSubscription matching = subscription("sub0", Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1)).setSearch("thinking").build());
        SessionSubscription nonMatching = subscription("sub1", Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1)).setSearch("orange").build());
        support.add(key("session0", "sub0"), matching);
        support.add(key("session0", "sub1"), nonMatching);

        Event event = KIND_1_EVENT.toBuilder().setContent("I think of yellow mice").build();
        assertThat(support.findMatching(event).collectList().block(), contains(matching));
    }

    @Test
    void itShouldTreatFailingSearchMatcherAsNoMatch() {
        // e.g. a matcher parsing queries with the syntax of the storage, failing on malformed queries
        SearchMatcher failing = (event, search) -> {
            if (search.contains("\"")) {
                throw new IllegalArgumentException("Malformed query");
            }
            return event.getContent().contains(search);
        };
        SimpleSubscriptionSupport support = new SimpleSubscriptionSupport(failing);

        List<SessionSubscription> matching = IntStream.range(0, 10)
                .mapToObj(i -> subscription("sub" + i, Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1)).setSearch("orange").build()))
                .toList();
        SessionSubscription malformed = subscription("malformed", Filter.newBuilder().setSearch("\"orange").build());
        support.add(key("session0", "malformed"), malformed);
        IntStream.range(0, matching.size()).forEach(i -> support.add(key("session" + (i + 1), "sub" + i), matching.get(i)));

        Event event = KIND_1_EVENT.toBuilder().setContent("I like orange juice").build();
        assertThat(support.findMatching(event).collectList().block(), containsInAnyOrder(matching.toArray()));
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

    @Test
    void itShouldFindSubscriptionsByEachIndexedAttribute() {
        ByteString id = randomBytes32();
        ByteString pubkey = randomBytes32();
        Event event = Event.newBuilder()
                .setId(id)
                .setPubkey(pubkey)
                .setKind(7)
                .setCreatedAt(42)
                .addTags(tag("e", "e-value"))
                .addTags(tag("p", "p-value", "relay-hint"))
                .addTags(tag("empty"))
                .build();

        SessionSubscription byId = subscription("byId", Filter.newBuilder().setIds(IdList.newBuilder().addValues(randomBytes32()).addValues(id)).build());
        SessionSubscription byAuthor = subscription("byAuthor", Filter.newBuilder().setAuthors(IdList.newBuilder().addValues(pubkey)).setKinds(KindList.newBuilder().addValues(7)).build());
        SessionSubscription byTag = subscription("byTag", Filter.newBuilder().addTags(tagFilter("p", "other", "p-value")).build());
        SessionSubscription byMultipleTags = subscription("byMultipleTags", Filter.newBuilder()
                .addTags(tagFilter("p", "p-value"))
                .addTags(tagFilter("e", "e-value"))
                .build());
        SessionSubscription byKind = subscription("byKind", Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1).addValues(7)).build());
        SessionSubscription bySince = subscription("bySince", Filter.newBuilder().setSince(42).build());
        SessionSubscription empty = subscription("empty", Filter.newBuilder().build());
        SessionSubscription bySecondFilter = subscription("bySecondFilter",
                Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1)).build(),
                Filter.newBuilder().addTags(tagFilter("e", "e-value")).build());
        List<SessionSubscription> matching = List.of(byId, byAuthor, byTag, byMultipleTags, byKind, bySince, empty, bySecondFilter);

        List<SessionSubscription> nonMatching = List.of(
                subscription("otherId", Filter.newBuilder().setIds(IdList.newBuilder().addValues(randomBytes32())).build()),
                // matches the index (author), but not the filter (kind)
                subscription("otherKindOfAuthor", Filter.newBuilder().setAuthors(IdList.newBuilder().addValues(pubkey)).setKinds(KindList.newBuilder().addValues(1)).build()),
                // matches the index (tag), but not the filter (author)
                subscription("otherAuthorOfTag", Filter.newBuilder()
                        .setAuthors(IdList.newBuilder().addValues(randomBytes32()))
                        .addTags(tagFilter("e", "e-value"))
                        .build()),
                // only first values of tags are matched
                subscription("secondTagValue", Filter.newBuilder().addTags(tagFilter("p", "relay-hint")).build()),
                // tag filters without values never match (also when indexed by another attribute)
                subscription("emptyTagFilter", Filter.newBuilder().addTags(tagFilter("empty")).build()),
                subscription("emptyAndMatchingTagFilter", Filter.newBuilder()
                        .addTags(tagFilter("empty"))
                        .addTags(tagFilter("e", "e-value"))
                        .build()),
                subscription("otherKind", Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1)).build()),
                subscription("until", Filter.newBuilder().setUntil(41).build())
        );

        for (int i = 0; i < matching.size(); i++) {
            sut.add(key("session" + i, "sub"), matching.get(i));
        }
        for (int i = 0; i < nonMatching.size(); i++) {
            sut.add(key("session" + i, "non-matching"), nonMatching.get(i));
        }

        assertThat(findMatching(event), containsInAnyOrder(matching.toArray()));
    }

    @Test
    void itShouldOnlyCheckCandidatesFoundViaTheIndex() {
        IntStream.range(0, 1_000).forEach(i -> sut.add(key("session" + i, "sub"),
                subscription("sub", Filter.newBuilder().setAuthors(IdList.newBuilder().addValues(randomBytes32())).build())));
        SessionSubscription matching = subscription("sub", Filter.newBuilder().setAuthors(IdList.newBuilder().addValues(KIND_1_EVENT.getPubkey())).build());
        sut.add(key("matching", "sub"), matching);

        assertThat(findMatching(KIND_1_EVENT), contains(matching));
        assertThat(sut.candidateCount(KIND_1_EVENT), is(1));
    }

    @Test
    void itShouldUpdateIndexWhenReplacingSubscription() {
        sut.add(key("session0", "sub0"), subscription("sub0", 1));
        assertThat(findMatching(KIND_1_EVENT), hasSize(1));

        SessionSubscription replacement = subscription("sub0", 2);
        sut.add(key("session0", "sub0"), replacement);

        assertThat(findMatching(KIND_1_EVENT), is(empty()));
        assertThat(findMatching(Event.newBuilder().setKind(2).build()), contains(replacement));
        assertThat("index entries of the replaced subscription are removed", sut.indexSize(), is(1));
    }

    @Test
    void itShouldCleanUpIndex() {
        sut.add(key("session0", "sub0"), subscription("sub0", Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1).addValues(2)).build()));
        sut.add(key("session0", "sub1"), subscription("sub1", Filter.newBuilder().setAuthors(IdList.newBuilder().addValues(randomBytes32())).build()));
        sut.add(key("session1", "sub0"), subscription("sub0", Filter.newBuilder().addTags(tagFilter("e", "value")).build()));
        sut.add(key("session1", "sub1"), subscription("sub1", Filter.newBuilder().build()));
        assertThat(sut.indexSize(), is(5));

        sut.remove(key("session1", "sub1"));
        assertThat(sut.indexSize(), is(4));

        sut.removeAll(new NostrWebSocketSession.SessionId("session0"));
        assertThat(sut.indexSize(), is(1));

        sut.removeAll(new NostrWebSocketSession.SessionId("session1"));
        assertThat(sut.indexSize(), is(0));
    }

    /**
     * A REQ might be handled while its websocket is being closed. If the subscription is added after all
     * subscriptions of the session have been removed, it must not be left behind.
     */
    @Test
    void itShouldNotKeepSubscriptionsOfClosedSessions() {
        NostrWebSocketSession closedSession = mock(NostrWebSocketSession.class);
        when(closedSession.isOpen()).thenReturn(false);

        sut.add(key("session0", "sub0"), new SessionSubscription(closedSession, ReqRequest.newBuilder()
                .setId("sub0")
                .addFilters(Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1)).build())
                .build()));

        assertThat(findMatching(KIND_1_EVENT), is(empty()));
        assertThat(sut.indexSize(), is(0));
    }

    /**
     * The session might still report to be open while it is being closed (e.g. tomcat sets its state to "closed" only
     * after the close handlers have been called): subscriptions added after `removeAll` must not be kept.
     */
    @Test
    void itShouldNotKeepSubscriptionsAddedAfterSessionHasBeenRemoved() {
        sut.add(key("session0", "sub0"), subscription("sub0", 1));
        sut.removeAll(new NostrWebSocketSession.SessionId("session0"));

        // session still reports to be open
        sut.add(key("session0", "sub1"), subscription("sub1", 1));

        assertThat(findMatching(KIND_1_EVENT), is(empty()));
        assertThat(sut.indexSize(), is(0));

        // other sessions are not affected
        SessionSubscription other = subscription("sub0", 1);
        sut.add(key("session1", "sub0"), other);
        assertThat(findMatching(KIND_1_EVENT), contains(other));
    }

    @Test
    void itShouldHandleConcurrentModifications() throws InterruptedException {
        int threadCount = 8;
        List<Thread> threads = IntStream.range(0, threadCount)
                .mapToObj(t -> Thread.ofVirtual().unstarted(() -> {
                    for (int i = 0; i < 1_000; i++) {
                        String sessionId = "session" + (i % 10);
                        sut.add(key(sessionId, "sub" + t), subscription("sub" + t, i % 3));
                        findMatching(KIND_1_EVENT);
                        if (i % 7 == 0) {
                            sut.remove(key(sessionId, "sub" + t));
                        }
                        if (i % 50 == 0) {
                            sut.removeAll(new NostrWebSocketSession.SessionId(sessionId));
                        }
                    }
                }))
                .toList();
        threads.forEach(Thread::start);
        for (Thread thread : threads) {
            thread.join();
        }

        IntStream.range(0, 10).forEach(i -> sut.removeAll(new NostrWebSocketSession.SessionId("session" + i)));
        assertThat(findMatching(KIND_1_EVENT), is(empty()));
        assertThat(sut.indexSize(), is(0));
    }
}
