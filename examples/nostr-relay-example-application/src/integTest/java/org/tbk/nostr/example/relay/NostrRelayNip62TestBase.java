package org.tbk.nostr.example.relay;

import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.nips.Nip9;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.util.MoreEvents;
import org.tbk.nostr.util.MoreTags;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

/**
 * Requests to vanish (NIP-62) on the wire, executed against all supported databases.
 *
 * <p>The NIP is pinned to the revision in {@code .github/nips.env}:
 * <a href="https://github.com/nostr-protocol/nips/blob/8b67ed190132be48668d8d0e04384e25f842435c/62.md">NIP-62</a>.
 */
final class NostrRelayNip62TestBase {
    static final String ALL_RELAYS = "ALL_RELAYS";
    static final String VANISHED = "blocked: The author asked to be forgotten.";

    private NostrRelayNip62TestBase() {
        throw new UnsupportedOperationException();
    }

    static long now() {
        return Instant.now().getEpochSecond();
    }

    static Event note(Signer signer, String content, long createdAt) {
        return MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), content).setCreatedAt(createdAt));
    }

    static Event giftWrap(Signer recipient, long createdAt) {
        Signer sender = SimpleSigner.random();
        return MoreEvents.finalize(sender, Nip1.createTextNote(sender.getPublicKey(), "wrapped")
                .setKind(1059)
                .setCreatedAt(createdAt)
                .addTags(MoreTags.p(recipient.getPublicKey())));
    }

    static Event vanish(Signer signer, long createdAt, String... relays) {
        Event.Builder event = Nip1.createTextNote(signer.getPublicKey(), "bye").setKind(62).setCreatedAt(createdAt);
        for (String relay : relays) {
            event.addTags(MoreTags.named("relay", relay));
        }
        return MoreEvents.finalize(signer, event);
    }

    static OkResponse publish(RawNostrClient client, Event event) {
        client.send(event);
        return client.next(Response::hasOk).getOk();
    }

    static List<Event> query(RawNostrClient client, String filterJson) {
        client.send("[\"REQ\",\"sub\",%s]".formatted(filterJson));
        List<Response> responses = client.until(it -> it.hasEose() || it.hasClosed());
        assertThat(responses.getLast().hasEose(), is(true));
        client.send("[\"CLOSE\",\"sub\"]");
        return responses.stream().filter(Response::hasEvent).map(it -> it.getEvent().getEvent()).toList();
    }

    static List<Event> queryAuthor(RawNostrClient client, Signer signer) {
        return query(client, "{\"authors\":[\"%s\"]}".formatted(signer.getPublicKey().value.toHex()));
    }

    static List<Event> queryWraps(RawNostrClient client, Signer recipient) {
        return query(client, "{\"kinds\":[1059],\"#p\":[\"%s\"]}".formatted(recipient.getPublicKey().value.toHex()));
    }

    static void awaitNoEvents(RawNostrClient client, Signer signer) {
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (!queryAuthor(client, signer).isEmpty()) {
            assertThat("events of the author are still stored", System.nanoTime() < deadline, is(true));
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    // NIP-62: relays must delete everything of the pubkey up to the created_at of the request (also its deletion
    // requests) and must not accept the deleted events again.
    static void itShouldDeleteEverythingOfTheAuthor(RelayUri relayUri, String relay) {
        Signer signer = SimpleSigner.random();
        Signer other = SimpleSigner.random();
        long now = now();
        Event older = note(signer, "older", now - 100);
        Event deletion = MoreEvents.finalize(signer, Nip9.createDeletionEventForEvent(note(signer, "deleted", now - 200)).setCreatedAt(now - 90));
        Event sameSecond = note(signer, "same second", now - 10);
        Event newer = note(signer, "newer", now - 5);
        Event foreign = MoreEvents.finalize(other, Nip1.createTextNote(other.getPublicKey(), "foreign")
                .setCreatedAt(now - 100)
                .addTags(MoreTags.p(signer.getPublicKey())));

        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            for (Event event : List.of(older, deletion, sameSecond, newer, foreign)) {
                assertThat(publish(client, event).getSuccess(), is(true));
            }

            OkResponse ok = publish(client, vanish(signer, now - 10, relay));
            assertThat(ok.getMessage(), ok.getSuccess(), is(true));

            assertThat(queryAuthor(client, signer), contains(newer));
            assertThat(queryAuthor(client, other), contains(foreign));

            for (Event deleted : List.of(older, deletion, sameSecond)) {
                OkResponse refused = publish(client, deleted);
                assertThat(refused.getSuccess(), is(false));
                assertThat(refused.getMessage(), is(VANISHED));
            }
            assertThat(publish(client, note(signer, "after", now - 9)).getSuccess(), is(true));
        }
    }

    // NIP-62: relays may keep the request for bookkeeping: it is not served.
    static void itShouldNotServeRequestsToVanish(RelayUri relayUri) {
        Signer signer = SimpleSigner.random();
        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            assertThat(publish(client, vanish(signer, now(), ALL_RELAYS)).getSuccess(), is(true));
            assertThat(queryAuthor(client, signer), is(empty()));
        }

        try (RawNostrClient client = RawNostrClient.connect(relayUri); RawNostrClient subscriber = RawNostrClient.connect(relayUri)) {
            subscriber.send("[\"REQ\",\"live\",{\"authors\":[\"%s\"]}]".formatted(signer.getPublicKey().value.toHex()));
            subscriber.next(Response::hasEose);

            long now = now();
            Event note = note(signer, "back again", now + 2);
            assertThat(publish(client, vanish(signer, now + 1, ALL_RELAYS)).getSuccess(), is(true));
            assertThat(publish(client, note).getSuccess(), is(true));

            // events arrive in order: the request would have come first
            assertThat(subscriber.next(Response::hasEvent).getEvent().getEvent(), is(note));
        }
    }

    // NIP-62: "Publishing a deletion request event (Kind 5) against a request to vanish has no effect."
    static void itShouldIgnoreDeletionOfRequestsToVanish(RelayUri relayUri) {
        Signer signer = SimpleSigner.random();
        long now = now();
        Event note = note(signer, "note", now - 100);
        Event vanish = vanish(signer, now - 10, ALL_RELAYS);
        Event deletion = MoreEvents.finalize(signer, Nip9.createDeletionEventForEvent(vanish).setCreatedAt(now - 5));

        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            assertThat(publish(client, note).getSuccess(), is(true));
            assertThat(publish(client, vanish).getSuccess(), is(true));
            assertThat(publish(client, deletion).getSuccess(), is(true));

            OkResponse refused = publish(client, note);
            assertThat(refused.getSuccess(), is(false));
            assertThat(refused.getMessage(), is(VANISHED));
            assertThat(queryAuthor(client, signer), contains(deletion));
        }
    }

    // NIP-62: relays should delete the gift wraps (NIP-59) addressed to the pubkey - here: up to the time of the request.
    static void itShouldDeleteGiftWrapsUpToTheRequest(RelayUri relayUri) {
        Signer signer = SimpleSigner.random();
        long now = now();
        Event before = giftWrap(signer, now - 100);
        Event after = giftWrap(signer, now - 5);

        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            assertThat(publish(client, before).getSuccess(), is(true));
            assertThat(publish(client, after).getSuccess(), is(true));

            assertThat(publish(client, vanish(signer, now - 10, ALL_RELAYS)).getSuccess(), is(true));

            assertThat(queryWraps(client, signer), contains(after));
            OkResponse refused = publish(client, before);
            assertThat(refused.getSuccess(), is(false));
            assertThat(refused.getMessage(), is(VANISHED));
            assertThat(publish(client, giftWrap(signer, now - 10)).getSuccess(), is(false));
            assertThat(publish(client, giftWrap(signer, now - 9)).getSuccess(), is(true));
        }
    }

    // NIP-62: a request must have at least one relay tag.
    static void itShouldRefuseRequestsWithoutRelay(RelayUri relayUri) {
        Signer signer = SimpleSigner.random();
        long now = now();
        Event note = note(signer, "note", now - 100);

        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            assertThat(publish(client, note).getSuccess(), is(true));

            for (Event request : List.of(vanish(signer, now), vanish(signer, now, "all_relays"), vanish(signer, now, "not a relay"))) {
                OkResponse refused = publish(client, request);
                assertThat(refused.getSuccess(), is(false));
                assertThat(refused.getMessage(), is("invalid: Missing relay tag."));
            }
            assertThat(queryAuthor(client, signer), contains(note));
        }
    }

    // NIP-62: a request naming other relays only is not for this relay.
    static void itShouldRefuseRequestsToOtherRelays(RelayUri relayUri, String... relays) {
        Signer signer = SimpleSigner.random();
        long now = now();
        Event note = note(signer, "note", now - 100);

        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            assertThat(publish(client, note).getSuccess(), is(true));

            OkResponse refused = publish(client, vanish(signer, now, relays));
            assertThat(refused.getSuccess(), is(false));
            assertThat(refused.getMessage(), is("blocked: Request to vanish is not addressed to this relay."));
            assertThat(queryAuthor(client, signer), contains(note));
            assertThat(publish(client, note(signer, "still welcome", now - 50)).getSuccess(), is(true));
        }
    }

    // not in NIP-62: a request from the future would refuse what the author publishes until then
    static void itShouldRefuseRequestsFromTheFuture(RelayUri relayUri) {
        Signer signer = SimpleSigner.random();
        long now = now();
        Event note = note(signer, "note", now - 100);

        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            assertThat(publish(client, note).getSuccess(), is(true));

            OkResponse refused = publish(client, vanish(signer, now + 3_600, ALL_RELAYS));
            assertThat(refused.getSuccess(), is(false));
            assertThat(refused.getMessage(), is("invalid: created_at is in the future."));
            assertThat(queryAuthor(client, signer), contains(note));

            // clocks may be a little off
            assertThat(publish(client, vanish(signer, now + 60, ALL_RELAYS)).getSuccess(), is(true));
            assertThat(queryAuthor(client, signer), is(empty()));
        }
    }

    // Authors with many events are deleted in the background, after the request was answered.
    static void itShouldDeleteAuthorsWithManyEvents(RelayUri relayUri, int count) {
        Signer signer = SimpleSigner.random();
        long now = now();
        List<Event> events = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            events.add(note(signer, "note " + i, now - 1_000 + i));
        }

        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            for (Event event : events) {
                assertThat(publish(client, event).getSuccess(), is(true));
            }
            assertThat(publish(client, vanish(signer, now, ALL_RELAYS)).getSuccess(), is(true));

            awaitNoEvents(client, signer);
            assertThat(publish(client, events.getLast()).getMessage(), is(VANISHED));
        }
    }
}
