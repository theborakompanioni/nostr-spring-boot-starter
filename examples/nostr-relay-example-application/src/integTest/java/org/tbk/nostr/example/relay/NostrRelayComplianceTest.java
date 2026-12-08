package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nip11.RelayInfoDocument;
import org.tbk.nostr.nip18.Nip18;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.nips.Nip40;
import org.tbk.nostr.nips.Nip42;
import org.tbk.nostr.nips.Nip70;
import org.tbk.nostr.nips.Nip9;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.proto.json.JsonWriter;
import org.tbk.nostr.util.MoreEvents;
import org.tbk.nostr.util.MoreTags;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

/**
 * Verifies the behaviour of the relay against the texts of the supported NIPs, on the wire.
 * Each test cites the requirement it verifies.
 *
 * <p>The NIPs are pinned to the revision in {@code .github/nips.env} (see {@link #itShouldReferenceThePinnedNipsRevision()}):
 * <a href="https://github.com/nostr-protocol/nips/blob/7b2b4633a305db26e8356bb5454a6c190ad6083e/01.md">NIP-01</a>,
 * <a href="https://github.com/nostr-protocol/nips/blob/7b2b4633a305db26e8356bb5454a6c190ad6083e/09.md">NIP-09</a>,
 * <a href="https://github.com/nostr-protocol/nips/blob/7b2b4633a305db26e8356bb5454a6c190ad6083e/11.md">NIP-11</a>,
 * <a href="https://github.com/nostr-protocol/nips/blob/7b2b4633a305db26e8356bb5454a6c190ad6083e/18.md">NIP-18</a>,
 * <a href="https://github.com/nostr-protocol/nips/blob/7b2b4633a305db26e8356bb5454a6c190ad6083e/40.md">NIP-40</a>,
 * <a href="https://github.com/nostr-protocol/nips/blob/7b2b4633a305db26e8356bb5454a6c190ad6083e/50.md">NIP-50</a>,
 * <a href="https://github.com/nostr-protocol/nips/blob/7b2b4633a305db26e8356bb5454a6c190ad6083e/70.md">NIP-70</a>.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "spec-test"})
class NostrRelayComplianceTest {

    private static final Duration NO_MESSAGE_TIMEOUT = Duration.ofMillis(500);

    @Autowired
    private RelayUri relayUri;

    private RawNostrClient connect() {
        return RawNostrClient.connect(relayUri);
    }

    private static String hex(Event event) {
        return HexFormat.of().formatHex(event.getId().toByteArray());
    }

    private static String pubkey(Signer signer) {
        return signer.getPublicKey().value.toHex();
    }

    private static OkResponse publish(RawNostrClient client, Event event) {
        client.send(event);
        return client.next(Response::hasOk).getOk();
    }

    private static List<Event> query(RawNostrClient client, String subscriptionId, String filtersJson) {
        client.send("[\"REQ\",\"%s\",%s]".formatted(subscriptionId, filtersJson));
        List<Response> responses = client.until(it -> it.hasEose() || it.hasClosed());
        assertThat("stored events must be followed by EOSE", responses.getLast().hasEose(), is(true));
        return responses.stream()
                .filter(Response::hasEvent)
                .peek(it -> assertThat(it.getEvent().getSubscriptionId(), is(subscriptionId)))
                .map(it -> it.getEvent().getEvent())
                .toList();
    }

    private static Response queryExpectingClosed(RawNostrClient client, String subscriptionId, String filtersJson) {
        client.send("[\"REQ\",\"%s\",%s]".formatted(subscriptionId, filtersJson));
        return client.next(it -> it.hasEose() || it.hasClosed());
    }

    private static void assertNoMessage(RawNostrClient client) {
        assertThat(client.poll(NO_MESSAGE_TIMEOUT).orElse(null), is(nullValue()));
    }

    // NIP-01: "If any of these lists is empty, no event can satisfy that condition, so the filter MUST NOT match any events."
    @Test
    void itShouldNotMatchAnyEventWithEmptyLists() {
        Signer signer = SimpleSigner.random();
        try (RawNostrClient client = connect()) {
            Event event = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM")
                    .addTags(MoreTags.named("t", "empty-lists")));
            assertThat(publish(client, event).getSuccess(), is(true));

            String author = pubkey(signer);
            assertThat(query(client, "ids", "{\"authors\":[\"%s\"],\"ids\":[]}".formatted(author)), is(empty()));
            assertThat(query(client, "kinds", "{\"authors\":[\"%s\"],\"kinds\":[]}".formatted(author)), is(empty()));
            assertThat(query(client, "tags", "{\"authors\":[\"%s\"],\"#t\":[]}".formatted(author)), is(empty()));
            assertThat(query(client, "authors", "{\"authors\":[]}"), is(empty()));
            assertThat(query(client, "e", "{\"#e\":[]}"), is(empty()));
            assertThat(query(client, "control", "{\"authors\":[\"%s\"]}".formatted(author)), contains(event));

            // and it does not match live events either
            try (RawNostrClient publisher = connect()) {
                assertThat(publish(publisher, MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM again")
                        .addTags(MoreTags.named("t", "empty-lists")))).getSuccess(), is(true));
            }
            Response live = client.next(Response::hasEvent);
            assertThat("only the control subscription matches", live.getEvent().getSubscriptionId(), is("control"));
            assertNoMessage(client);
        }
    }

    // NIP-01: "When limit is zero, the relay MUST NOT return stored events for that filter. After the initial queries
    // for all filters are complete, the relay MUST send EOSE and MUST keep the subscription active for newly received
    // matching events."
    @Test
    void itShouldNotReturnStoredEventsForLimitZeroButKeepTheSubscriptionActive() {
        Signer signer = SimpleSigner.random();
        try (RawNostrClient client = connect()) {
            assertThat(publish(client, MoreEvents.createFinalizedTextNote(signer, "stored")).getSuccess(), is(true));

            assertThat(query(client, "sub", "{\"authors\":[\"%s\"],\"limit\":0}".formatted(pubkey(signer))), is(empty()));

            Event live = MoreEvents.createFinalizedTextNote(signer, "live");
            try (RawNostrClient publisher = connect()) {
                assertThat(publish(publisher, live).getSuccess(), is(true));
            }
            Response response = client.next(Response::hasEvent);
            assertThat(response.getEvent().getSubscriptionId(), is("sub"));
            assertThat(response.getEvent().getEvent(), is(live));
        }
    }

    // NIP-01: "When limit: n is present it is assumed that the events returned in the initial query will be the last
    // n events ordered by the created_at. Newer events should appear first, and in the case of ties the event with the
    // lowest id (first in lexical order) should be first."
    @Test
    void itShouldReturnNewestEventsFirstAndOrderTiesByLowestId() {
        Signer signer = SimpleSigner.random();
        long now = Instant.now().getEpochSecond();
        List<Event> events = IntStream.range(0, 6)
                .mapToObj(i -> MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM" + i)
                        .setCreatedAt(now - (i / 3))))
                .toList();

        try (RawNostrClient client = connect()) {
            events.forEach(it -> assertThat(publish(client, it).getSuccess(), is(true)));

            List<Event> expected = events.stream()
                    .sorted(Comparator.comparingLong(Event::getCreatedAt).reversed()
                            .thenComparing(NostrRelayComplianceTest::hex))
                    .toList();

            assertThat(query(client, "all", "{\"authors\":[\"%s\"]}".formatted(pubkey(signer))), is(expected));
            assertThat(query(client, "limited", "{\"authors\":[\"%s\"],\"limit\":2}".formatted(pubkey(signer))), is(expected.subList(0, 2)));
            // multiple filters are merged in the same order
            assertThat(query(client, "multiple", "{\"authors\":[\"%s\"],\"limit\":1},{\"authors\":[\"%s\"],\"limit\":4}"
                    .formatted(pubkey(signer), pubkey(signer))), is(expected.subList(0, 4)));
        }
    }

    // NIP-11 "max_limit": "the relay server will clamp each filter's limit value to this number"
    @Test
    void itShouldClampLimitsInsteadOfRefusingTheRequest() {
        Signer signer = SimpleSigner.random();
        try (RawNostrClient client = connect()) {
            Event event = MoreEvents.createFinalizedTextNote(signer, "GM");
            assertThat(publish(client, event).getSuccess(), is(true));

            assertThat(query(client, "sub", "{\"authors\":[\"%s\"],\"limit\":99999999}".formatted(pubkey(signer))), contains(event));
        }
    }

    // NIP-01: "The ids, authors, #e and #p filter lists MUST contain exact 64-character lowercase hex values."
    // NIP-01: "CLOSED messages MUST be sent in response to a REQ when the relay refuses to fulfill it."
    @Test
    void itShouldRefuseInvalidFiltersWithClosed() {
        try (RawNostrClient client = connect()) {
            for (String filter : List.of(
                    "{\"ids\":[\"abcdef\"]}",
                    "{\"authors\":[\"%s\"]}".formatted("A".repeat(64)),
                    "{\"#e\":[\"abcdef\"]}",
                    "{\"#p\":[\"abcdef\"]}",
                    "{\"kinds\":[-1]}",
                    "{\"limit\":-1}",
                    "[]"
            )) {
                Response response = queryExpectingClosed(client, "invalid", filter);
                assertThat(filter, response.hasClosed(), is(true));
                assertThat(response.getClosed().getSubscriptionId(), is("invalid"));
                assertThat(response.getClosed().getMessage(), startsWith("invalid: "));
            }
        }
    }

    // NIP-01: "<subscription_id> is an arbitrary, non-empty string of max length 64 chars."
    @Test
    void itShouldValidateSubscriptionIds() {
        try (RawNostrClient client = connect()) {
            String tooLong = "x".repeat(65);
            Response response = queryExpectingClosed(client, tooLong, "{}");
            assertThat(response.getClosed().getSubscriptionId(), is(tooLong));
            assertThat(response.getClosed().getMessage(), startsWith("invalid: "));

            Response empty = queryExpectingClosed(client, "", "{}");
            assertThat(empty.getClosed().getMessage(), startsWith("invalid: "));

            assertThat(query(client, "x".repeat(64), "{\"limit\":0}"), is(empty()));
        }
    }

    // NIP-01: CLOSED is only sent for subscriptions refused or ended by the relay - a CLOSE is not answered,
    // and no events are sent for the subscription afterwards.
    @Test
    void itShouldStopSendingEventsAfterCloseWithoutResponding() {
        Signer signer = SimpleSigner.random();
        try (RawNostrClient client = connect()) {
            assertThat(query(client, "sub", "{\"authors\":[\"%s\"]}".formatted(pubkey(signer))), is(empty()));

            client.send("[\"CLOSE\",\"sub\"]");
            assertNoMessage(client);

            try (RawNostrClient publisher = connect()) {
                assertThat(publish(publisher, MoreEvents.createFinalizedTextNote(signer, "GM")).getSuccess(), is(true));
            }
            assertNoMessage(client);
        }
    }

    // a CLOSE with an invalid subscription id is a protocol error of the client, not an internal error
    @Test
    void itShouldAnswerCloseWithInvalidSubscriptionIdWithNotice() {
        try (RawNostrClient client = connect()) {
            for (String id : List.of("", "x".repeat(65))) {
                client.send("[\"CLOSE\",\"%s\"]".formatted(id));
                assertThat(client.next(Response::hasNotice).getNotice().getMessage(), startsWith("invalid: "));
            }
        }
    }

    // NIP-01: "a new REQ is sent using the same <subscription_id> (in which case a new subscription is created,
    // replacing the old one)"
    @Test
    void itShouldReplaceSubscriptionsWithTheSameId() {
        Signer signer0 = SimpleSigner.random();
        Signer signer1 = SimpleSigner.random();
        try (RawNostrClient client = connect()) {
            assertThat(query(client, "sub", "{\"authors\":[\"%s\"]}".formatted(pubkey(signer0))), is(empty()));
            assertThat(query(client, "sub", "{\"authors\":[\"%s\"]}".formatted(pubkey(signer1))), is(empty()));

            Event event1 = MoreEvents.createFinalizedTextNote(signer1, "GM1");
            try (RawNostrClient publisher = connect()) {
                assertThat(publish(publisher, MoreEvents.createFinalizedTextNote(signer0, "GM0")).getSuccess(), is(true));
                assertThat(publish(publisher, event1).getSuccess(), is(true));
            }
            assertThat(client.next(Response::hasEvent).getEvent().getEvent(), is(event1));
            assertNoMessage(client);
        }
    }

    // NIP-01: "duplicate:" must only be used for events that are already stored - a client will not send the event
    // again. Events that cannot be stored (postgres cannot store strings containing NUL characters) must be answered
    // with "false" (and must not be passed on to subscribers).
    @Test
    void itShouldNotAcknowledgeEventsThatCannotBeStoredAsDuplicates() {
        Signer signer = SimpleSigner.random();
        Event event = MoreEvents.createFinalizedTextNote(signer, "NUL\u0000character");
        try (RawNostrClient client = connect(); RawNostrClient subscriber = connect()) {
            query(subscriber, "sub", "{\"ids\":[\"%s\"],\"limit\":0}".formatted(hex(event)));

            OkResponse ok = publish(client, event);
            assertThat(ok.getMessage(), ok.getSuccess(), is(false));
            assertThat(ok.getMessage(), startsWith("error: "));

            assertNoMessage(subscriber);
        }
    }

    // NIP-01: duplicates are acknowledged with "true" and the "duplicate" prefix
    // (`["OK", "b1a649ebe8...", true, "duplicate: already have this event"]`), and not passed on again.
    @Test
    void itShouldAcknowledgeDuplicates() {
        Signer signer = SimpleSigner.random();
        Event event = MoreEvents.createFinalizedTextNote(signer, "GM");
        try (RawNostrClient client = connect(); RawNostrClient subscriber = connect()) {
            assertThat(query(subscriber, "sub", "{\"authors\":[\"%s\"]}".formatted(pubkey(signer))), is(empty()));

            OkResponse ok0 = publish(client, event);
            assertThat(ok0.getSuccess(), is(true));
            assertThat(ok0.getMessage(), is(""));
            assertThat(subscriber.next(Response::hasEvent).getEvent().getEvent(), is(event));

            OkResponse ok1 = publish(client, event);
            assertThat(ok1.getEventId(), is(event.getId()));
            assertThat(ok1.getSuccess(), is(true));
            assertThat(ok1.getMessage(), startsWith("duplicate: "));
            assertNoMessage(subscriber);
        }
    }

    // NIP-01: OK messages MUST be sent in response to EVENT messages - also for events that cannot be read (if the id
    // can be read), with a machine-readable prefix.
    @Test
    void itShouldRespondWithOkToUnreadableEvents() {
        String id = "0".repeat(64);
        try (RawNostrClient client = connect()) {
            client.send("[\"EVENT\",{\"id\":\"%s\",\"kind\":\"not-a-number\"}]".formatted(id));
            OkResponse ok = client.next(Response::hasOk).getOk();
            assertThat(HexFormat.of().formatHex(ok.getEventId().toByteArray()), is(id));
            assertThat(ok.getSuccess(), is(false));
            assertThat(ok.getMessage(), startsWith("invalid: "));
        }
    }

    // NIP-01: ephemeral events "are not expected to be stored by relays" - but passed on to subscribers.
    @Test
    void itShouldPassOnEphemeralEventsWithoutStoringThem() {
        Signer signer = SimpleSigner.random();
        Event ephemeral = MoreEvents.finalize(signer, Nip1.createEphemeralEvent(signer.getPublicKey(), "ephemeral"));
        try (RawNostrClient client = connect(); RawNostrClient subscriber = connect()) {
            assertThat(query(subscriber, "sub", "{\"authors\":[\"%s\"]}".formatted(pubkey(signer))), is(empty()));

            OkResponse ok = publish(client, ephemeral);
            assertThat(ok.getSuccess(), is(true));
            assertThat(subscriber.next(Response::hasEvent).getEvent().getEvent(), is(ephemeral));

            assertThat(query(client, "stored", "{\"authors\":[\"%s\"]}".formatted(pubkey(signer))), is(empty()));
        }
    }

    // ephemeral events are not stored, hence cannot be recognized as duplicates: an ephemeral event sent again is
    // accepted and passed on again (clients are expected to deduplicate events by id).
    @Test
    void itShouldPassOnEphemeralEventsSentAgain() {
        Signer signer = SimpleSigner.random();
        Event ephemeral = MoreEvents.finalize(signer, Nip1.createEphemeralEvent(signer.getPublicKey(), "ephemeral"));
        try (RawNostrClient client = connect(); RawNostrClient subscriber = connect()) {
            assertThat(query(subscriber, "sub", "{\"authors\":[\"%s\"]}".formatted(pubkey(signer))), is(empty()));

            for (int i = 0; i < 2; i++) {
                OkResponse ok = publish(client, ephemeral);
                assertThat(ok.getSuccess(), is(true));
                assertThat(ok.getMessage(), is(""));
                assertThat(subscriber.next(Response::hasEvent).getEvent().getEvent(), is(ephemeral));
            }
            assertNoMessage(subscriber);

            assertThat(query(client, "stored", "{\"ids\":[\"%s\"]}".formatted(hex(ephemeral))), is(empty()));
        }
    }

    // ephemeral events are not stored: there is nothing to expire (NIP-40), but they are accepted and passed on
    @Test
    void itShouldPassOnEphemeralEventsWithExpiration() {
        Signer signer = SimpleSigner.random();
        Event ephemeral = MoreEvents.finalize(signer, Nip1.createEphemeralEvent(signer.getPublicKey(), "ephemeral")
                .addTags(MoreTags.named("expiration", Long.toString(Instant.now().plusSeconds(3_600).getEpochSecond()))));
        try (RawNostrClient client = connect(); RawNostrClient subscriber = connect()) {
            assertThat(query(subscriber, "sub", "{\"authors\":[\"%s\"]}".formatted(pubkey(signer))), is(empty()));

            OkResponse ok = publish(client, ephemeral);
            assertThat(ok.getSuccess(), is(true));
            assertThat(ok.getMessage(), is(""));
            assertThat(subscriber.next(Response::hasEvent).getEvent().getEvent(), is(ephemeral));

            assertThat(query(client, "stored", "{\"ids\":[\"%s\"]}".formatted(hex(ephemeral))), is(empty()));
        }
    }

    // NIP-42: "Relays MUST exclude kind: 22242 events from being broadcasted to any client."
    @Test
    void itShouldNotPassOnAuthEventsSentAsEvents() {
        Signer signer = SimpleSigner.random();
        Event authEvent = MoreEvents.finalize(signer, Nip42.createAuthEvent(signer.getPublicKey(), "challenge", relayUri));
        try (RawNostrClient client = connect(); RawNostrClient subscriber = connect()) {
            assertThat(query(subscriber, "sub", "{\"authors\":[\"%s\"]}".formatted(pubkey(signer))), is(empty()));

            OkResponse ok = publish(client, authEvent);
            assertThat(ok.getSuccess(), is(false));
            assertThat(ok.getMessage(), startsWith("invalid: "));
            assertNoMessage(subscriber);
        }
    }

    // NIP-01: "for each combination of pubkey and kind, only the latest event MUST be stored by relays" and "In case
    // of replaceable events with the same timestamp, the event with the lowest id (first in lexical order) should be
    // retained, and the other discarded."
    @Test
    void itShouldOnlyKeepTheLatestVersionOfReplaceableEvents() {
        Signer signer = SimpleSigner.random();
        long now = Instant.now().getEpochSecond();
        Event older = MoreEvents.finalize(signer, Nip1.createReplaceableEvent(signer.getPublicKey(), "older").setCreatedAt(now - 10));
        List<Event> sameTimestamp = IntStream.range(0, 2)
                .mapToObj(i -> MoreEvents.finalize(signer, Nip1.createReplaceableEvent(signer.getPublicKey(), "newer" + i).setCreatedAt(now)))
                .sorted(Comparator.comparing(NostrRelayComplianceTest::hex))
                .toList();
        Event lowestId = sameTimestamp.get(0);
        Event higherId = sameTimestamp.get(1);

        try (RawNostrClient client = connect()) {
            assertThat(publish(client, older).getSuccess(), is(true));
            assertThat(publish(client, higherId).getSuccess(), is(true));
            assertThat(publish(client, lowestId).getSuccess(), is(true));

            OkResponse olderAgain = publish(client, older);
            assertThat(olderAgain.getSuccess(), is(true));
            assertThat(olderAgain.getMessage(), startsWith("duplicate: "));

            OkResponse higherIdAgain = publish(client, higherId);
            assertThat(higherIdAgain.getMessage(), startsWith("duplicate: "));

            assertThat(query(client, "sub", "{\"authors\":[\"%s\"],\"kinds\":[%d]}"
                    .formatted(pubkey(signer), lowestId.getKind())), contains(lowestId));
        }
    }

    // NIP-09: "Publishing a deletion request event against a deletion request has no effect."
    @Test
    void itShouldIgnoreDeletionRequestsOfDeletionRequests() {
        Signer signer = SimpleSigner.random();
        Event note = MoreEvents.createFinalizedTextNote(signer, "GM");
        Event deletion = MoreEvents.finalize(signer, Nip9.createDeletionEventForEvent(note));
        Event deletionOfDeletion = MoreEvents.finalize(signer, Nip9.createDeletionEventForEvent(deletion));

        try (RawNostrClient client = connect()) {
            assertThat(publish(client, note).getSuccess(), is(true));
            assertThat(publish(client, deletion).getSuccess(), is(true));
            assertThat(publish(client, deletionOfDeletion).getSuccess(), is(true));

            assertThat(query(client, "sub", "{\"authors\":[\"%s\"]}".formatted(pubkey(signer))),
                    containsInAnyOrder(deletion, deletionOfDeletion));

            // the note is still deleted
            OkResponse ok = publish(client, note);
            assertThat(ok.getSuccess(), is(false));
            assertThat(ok.getMessage(), startsWith("blocked: "));
        }
    }

    // NIP-09: "Relays SHOULD delete or stop publishing any referenced events that have an identical pubkey as the
    // deletion request." - deleted events are not returned (right after the deletion has been acknowledged), and
    // neither accepted nor passed on again.
    @Test
    void itShouldStopPublishingDeletedEvents() {
        Signer signer = SimpleSigner.random();
        Event note = MoreEvents.createFinalizedTextNote(signer, "GM");
        Event deletion = MoreEvents.finalize(signer, Nip9.createDeletionEventForEvent(note));

        try (RawNostrClient client = connect(); RawNostrClient subscriber = connect()) {
            assertThat(publish(client, note).getSuccess(), is(true));
            assertThat(publish(client, deletion).getSuccess(), is(true));
            assertThat(query(client, "sub", "{\"kinds\":[1],\"authors\":[\"%s\"]}".formatted(pubkey(signer))), is(empty()));

            assertThat(query(subscriber, "live", "{\"kinds\":[1],\"authors\":[\"%s\"]}".formatted(pubkey(signer))), is(empty()));
            OkResponse ok = publish(client, note);
            assertThat(ok.getSuccess(), is(false));
            assertThat(ok.getMessage(), startsWith("blocked: "));
            assertNoMessage(subscriber);
        }
    }

    // NIP-09: "When an a tag is used, relays SHOULD delete all versions of the replaceable event up to the created_at
    // timestamp of the deletion request event."
    @Test
    void itShouldOnlyDeleteVersionsUpToTheCreatedAtOfTheDeletionRequest() {
        Signer signer = SimpleSigner.random();
        long now = Instant.now().getEpochSecond();
        int kind = 30_023;
        Event older = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "older", kind, "test")
                .setCreatedAt(now - 10));
        Event deletion = MoreEvents.finalize(signer, Nip9.createDeletionEventForAddressableEvent(signer.getPublicKey(), kind, "test")
                .setCreatedAt(now - 5));
        Event newer = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "newer", kind, "test")
                .setCreatedAt(now));
        Event otherIdentifier = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "other", kind, "other")
                .setCreatedAt(now - 10));

        try (RawNostrClient client = connect()) {
            assertThat(publish(client, older).getSuccess(), is(true));
            assertThat(publish(client, otherIdentifier).getSuccess(), is(true));
            assertThat(publish(client, deletion).getSuccess(), is(true));
            assertThat(query(client, "deleted", "{\"kinds\":[%d],\"authors\":[\"%s\"]}".formatted(kind, pubkey(signer))),
                    contains(otherIdentifier));

            // a version created after the deletion request is accepted (and the older version cannot be republished)
            assertThat(publish(client, newer).getSuccess(), is(true));
            assertThat(publish(client, older).getSuccess(), is(false));
            assertThat(query(client, "newer", "{\"kinds\":[%d],\"authors\":[\"%s\"]}".formatted(kind, pubkey(signer))),
                    contains(newer, otherIdentifier));
        }
    }

    // NIP-09: a deletion request deleting a newer version must not affect it (sent after the newer version).
    @Test
    void itShouldNotDeleteVersionsNewerThanTheDeletionRequest() {
        Signer signer = SimpleSigner.random();
        long now = Instant.now().getEpochSecond();
        Event newer = MoreEvents.finalize(signer, Nip1.createReplaceableEvent(signer.getPublicKey(), "newer").setCreatedAt(now));
        Event deletion = MoreEvents.finalize(signer, Nip9.createDeletionEventForReplaceableEvent(signer.getPublicKey(), newer.getKind())
                .setCreatedAt(now - 5));

        try (RawNostrClient client = connect()) {
            assertThat(publish(client, newer).getSuccess(), is(true));
            assertThat(publish(client, deletion).getSuccess(), is(true));
            assertThat(query(client, "sub", "{\"kinds\":[%d],\"authors\":[\"%s\"]}".formatted(newer.getKind(), pubkey(signer))),
                    contains(newer));
        }
    }

    // NIP-40: "Relays SHOULD drop any events that are published to them if they are expired."
    @Test
    void itShouldRejectExpiredEvents() {
        Signer signer = SimpleSigner.random();
        Event expired = MoreEvents.finalize(signer, Nip40.expire(Nip1.createTextNote(signer.getPublicKey(), "expired"),
                Instant.now().minusSeconds(1)));

        try (RawNostrClient client = connect(); RawNostrClient subscriber = connect()) {
            assertThat(query(subscriber, "sub", "{\"authors\":[\"%s\"]}".formatted(pubkey(signer))), is(empty()));

            OkResponse ok = publish(client, expired);
            assertThat(ok.getSuccess(), is(false));
            assertThat(ok.getMessage(), is("invalid: Event has expired."));
            assertNoMessage(subscriber);
        }
    }

    // NIP-70: "The default behavior of a relay MUST be to reject any event that contains ["-"]." (authentication is
    // disabled in this test) and "If a repost of a protected event embeds the event anyway, relays SHOULD summarily
    // reject it."
    @Test
    void itShouldRejectProtectedEventsAndRepostsEmbeddingThem() {
        Signer signer = SimpleSigner.random();
        Event protectedEvent = MoreEvents.finalize(signer, Nip70.protect(Nip1.createTextNote(signer.getPublicKey(), "protected")));
        Event repost = MoreEvents.finalize(signer, Nip18.repost(signer.getPublicKey(), protectedEvent, relayUri));

        try (RawNostrClient client = connect()) {
            OkResponse ok0 = publish(client, protectedEvent);
            assertThat(ok0.getSuccess(), is(false));
            assertThat(ok0.getMessage(), startsWith("blocked: "));

            OkResponse ok1 = publish(client, repost);
            assertThat(ok1.getSuccess(), is(false));
            assertThat(ok1.getMessage(), startsWith("blocked: "));
        }
    }

    // NIP-18: "The content of a repost event is the stringified JSON of the reposted note. It MAY also be empty"
    @Test
    void itShouldAcceptRepostsWithEmptyContent() {
        Signer signer = SimpleSigner.random();
        Event note = MoreEvents.createFinalizedTextNote(signer, "GM");
        Event repost = MoreEvents.finalize(signer, Nip18.repost(signer.getPublicKey(), note, relayUri).setContent(""));

        try (RawNostrClient client = connect()) {
            OkResponse ok = publish(client, repost);
            assertThat(ok.getMessage(), ok.getSuccess(), is(true));
        }
    }

    // NIP-01: "CLOSED messages MUST be sent in response to a REQ when the relay refuses to fulfill it."
    // Search (NIP-50) is not supported: ignoring the query would return events not matching it.
    @Test
    void itShouldRefuseSearchSubscriptions() {
        Signer signer = SimpleSigner.random();
        try (RawNostrClient client = connect(); RawNostrClient subscriber = connect()) {
            Response response = queryExpectingClosed(subscriber, "search",
                    "{\"kinds\":[1]},{\"authors\":[\"%s\"],\"search\":\"orange\"}".formatted(pubkey(signer)));
            assertThat(response.hasClosed(), is(true));
            assertThat(response.getClosed().getSubscriptionId(), is("search"));
            assertThat(response.getClosed().getMessage(), startsWith("error: "));

            // no subscription has been registered
            assertThat(publish(client, MoreEvents.createFinalizedTextNote(signer, "I like orange juice")).getSuccess(), is(true));
            assertNoMessage(subscriber);
        }
    }

    // NIP-11: "Relays MUST accept CORS requests by sending Access-Control-Allow-Origin, Access-Control-Allow-Headers,
    // and Access-Control-Allow-Methods headers."
    @Test
    void itShouldServeRelayInfoDocumentWithCorsHeaders() throws Exception {
        URI httpUri = URI.create(relayUri.getUri().toString().replaceFirst("^ws", "http"));
        try (HttpClient httpClient = HttpClient.newHttpClient()) {
            HttpResponse<String> response = httpClient.send(HttpRequest.newBuilder(httpUri)
                    .header("Accept", "application/nostr+json, application/json;q=0.9")
                    .header("Origin", "https://example.com")
                    .GET()
                    .build(), HttpResponse.BodyHandlers.ofString());

            assertThat(response.statusCode(), is(200));
            assertThat(response.body(), containsString("\"supported_nips\""));

            // NIP-11 "limitation": advertises the limits applied to filters
            RelayInfoDocument.Limitation limitation = RelayInfoDocument.fromJson(response.body()).getLimitation();
            assertThat(limitation, is(notNullValue()));
            assertThat(limitation.getMaxLimit(), is(2100));
            assertThat(limitation.getDefaultLimit(), is(100));
            assertThat(limitation.getMaxSubidLength(), is(64));
            assertThat(response.headers().firstValue("Access-Control-Allow-Origin").orElse(null), is("*"));
            assertThat(response.headers().firstValue("Access-Control-Allow-Headers").orElse(null), is(notNullValue()));
            assertThat(response.headers().firstValue("Access-Control-Allow-Methods").orElse(null), containsString("GET"));
        }
    }

    // NIP-01: an unknown verb is answered with a NOTICE (and the connection stays usable)
    @Test
    void itShouldAnswerUnknownMessagesWithNotice() {
        try (RawNostrClient client = connect()) {
            client.send("[\"UNKNOWN\",\"test\"]");
            assertThat(client.next().hasNotice(), is(true));

            assertThat(query(client, "sub", "{\"limit\":0}"), is(empty()));
        }
    }

    // the NIPs referenced by the compliance tests must be the pinned revision (.github/nips.env): update both together
    @Test
    void itShouldReferenceThePinnedNipsRevision() throws Exception {
        Path root = Path.of("").toAbsolutePath();
        while (!Files.exists(root.resolve(".github/nips.env"))) {
            root = root.getParent();
            assertThat("repository root not found", root, is(notNullValue()));
        }
        String pinned = Files.readAllLines(root.resolve(".github/nips.env")).stream()
                .filter(it -> it.startsWith("NIPS_COMMIT="))
                .map(it -> it.substring("NIPS_COMMIT=".length()).trim())
                .findFirst()
                .orElseThrow();

        Pattern nipsLink = Pattern.compile("github\\.com/nostr-protocol/nips/(?:blob|tree)/([0-9a-z]+)/");
        Path tests = root.resolve("examples/nostr-relay-example-application/src/integTest/java");
        List<Path> complianceTests;
        try (Stream<Path> files = Files.walk(tests)) {
            complianceTests = files.filter(it -> it.getFileName().toString().endsWith("ComplianceTest.java")).toList();
        }
        assertThat(complianceTests, is(not(empty())));
        for (Path file : complianceTests) {
            Matcher matcher = nipsLink.matcher(Files.readString(file));
            boolean found = false;
            while (matcher.find()) {
                found = true;
                assertThat(file.getFileName() + " links another NIPs revision", matcher.group(1), is(pinned));
            }
            assertThat(file.getFileName() + " links the NIPs", found, is(true));
        }
    }

    // sanity check: the raw client sends events as the json writer does
    @Test
    void itShouldPublishEventsViaRawClient() {
        Signer signer = SimpleSigner.random();
        Event event = MoreEvents.createFinalizedTextNote(signer, "GM");
        try (RawNostrClient client = connect()) {
            client.send("[\"EVENT\",%s]".formatted(JsonWriter.toJson(event)));
            OkResponse ok = client.next(Response::hasOk).getOk();
            assertThat(ok.getEventId(), is(event.getId()));
            assertThat(ok.getSuccess(), is(true));
            assertThat(query(client, "sub", "{\"ids\":[\"%s\"]}".formatted(hex(event))), contains(event));
        }
    }
}
