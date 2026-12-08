package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.proto.TagFilter;
import org.tbk.nostr.proto.TagValue;
import org.tbk.nostr.relay.NostrSupport;
import org.tbk.nostr.relay.handler.DefaultReqRequestHandler;
import org.tbk.nostr.relay.handler.ReqRequestHandler;
import org.tbk.nostr.util.MoreEvents;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Collection;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;

/**
 * Verifies that no event is missed by a subscription, if the event is stored while the stored events of the
 * subscription are queried (i.e. after the query has been executed, but before {@code EOSE} has been sent).
 *
 * <p>The query of the subscription under test is paused (after it has been executed) until the event has been
 * published by another client: the event is not part of the stored events, hence it must be sent as live event.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = {NostrRelayTestConfig.class, NostrRelaySubscriptionRaceTest.PausingQueryConfig.class})
@ActiveProfiles({"test", "spec-test"})
class NostrRelaySubscriptionRaceTest {

    private static final String PAUSED_TAG_VALUE = "paused-query-" + System.nanoTime();

    private static final CountDownLatch queryExecuted = new CountDownLatch(1);

    private static final CountDownLatch eventPublished = new CountDownLatch(1);

    @TestConfiguration(proxyBeanMethods = false)
    static class PausingQueryConfig {

        // replaces the default handler (conditional on a missing bean): queries the stored events with a support
        // pausing after queries with filters for the tag value used in this test
        @Bean
        ReqRequestHandler pausingReqRequestHandler(NostrSupport nostrSupport) {
            return new DefaultReqRequestHandler(new NostrSupport() {
                @Override
                public Mono<OkResponse> createEvent(Event event) {
                    return nostrSupport.createEvent(event);
                }

                @Override
                public Flux<Event> findAll(Collection<Filter> filters) {
                    if (!isPausedQuery(filters)) {
                        return nostrSupport.findAll(filters);
                    }
                    return nostrSupport.findAll(filters).collectList()
                            .doOnNext(it -> {
                                queryExecuted.countDown();
                                try {
                                    if (!eventPublished.await(10, TimeUnit.SECONDS)) {
                                        throw new IllegalStateException("Event has not been published in time");
                                    }
                                } catch (InterruptedException e) {
                                    Thread.currentThread().interrupt();
                                    throw new IllegalStateException(e);
                                }
                            })
                            .flatMapIterable(it -> it);
                }
            });
        }

        private static boolean isPausedQuery(Collection<Filter> filters) {
            return filters.stream()
                    .flatMap(it -> it.getTagsList().stream())
                    .map(TagFilter::getValuesList)
                    .anyMatch(it -> it.contains(PAUSED_TAG_VALUE));
        }
    }

    @Autowired
    private RelayUri relayUri;

    @Test
    void itShouldSendEventsStoredWhileQueryingStoredEvents() throws InterruptedException {
        Signer signer = SimpleSigner.random();
        Event event = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM")
                .addTags(TagValue.newBuilder().setName("t").addValues(PAUSED_TAG_VALUE).build()));

        try (RawNostrClient subscriber = RawNostrClient.connect(relayUri);
             RawNostrClient publisher = RawNostrClient.connect(relayUri)) {
            subscriber.send("[\"REQ\",\"race\",{\"#t\":[\"%s\"]}]".formatted(PAUSED_TAG_VALUE));
            assertThat("query has been executed", queryExecuted.await(10, TimeUnit.SECONDS), is(true));

            // published while the subscriber's query is paused: not part of its stored events
            publisher.send(event);
            OkResponse ok = publisher.next(Response::hasOk).getOk();
            assertThat(ok.getMessage(), ok.getSuccess(), is(true));
            eventPublished.countDown();

            // the event is sent as live event (before EOSE), and not as stored event
            List<Response> responses = subscriber.until(Response::hasEose);
            List<Event> events = responses.stream()
                    .filter(Response::hasEvent)
                    .filter(it -> it.getEvent().getSubscriptionId().equals("race"))
                    .map(it -> it.getEvent().getEvent())
                    .toList();
            assertThat(events, contains(event));
        }
    }
}
