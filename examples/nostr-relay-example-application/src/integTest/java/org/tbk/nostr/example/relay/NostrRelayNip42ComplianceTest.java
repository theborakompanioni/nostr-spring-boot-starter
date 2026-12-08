package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.nips.Nip42;
import org.tbk.nostr.nips.Nip70;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.proto.json.JsonWriter;
import org.tbk.nostr.util.MoreEvents;

import java.time.Instant;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

/**
 * Verifies NIP-42 (and NIP-70 with authentication enabled) on the wire.
 *
 * <p>The NIPs are pinned to the revision in {@code .github/nips.env}:
 * <a href="https://github.com/nostr-protocol/nips/blob/7b2b4633a305db26e8356bb5454a6c190ad6083e/42.md">NIP-42</a>,
 * <a href="https://github.com/nostr-protocol/nips/blob/7b2b4633a305db26e8356bb5454a6c190ad6083e/70.md">NIP-70</a>.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "nip42-test"})
class NostrRelayNip42ComplianceTest {

    @Autowired
    private RelayUri relayUri;

    private record Connection(RawNostrClient client, String challenge) implements AutoCloseable {
        @Override
        public void close() {
            client.close();
        }
    }

    // NIP-42: "it MUST send an AUTH challenge immediately after the connection is established"
    private Connection connect() {
        RawNostrClient client = RawNostrClient.connect(relayUri);
        Response first = client.next();
        assertThat(first.hasAuth(), is(true));
        return new Connection(client, first.getAuth().getChallenge());
    }

    private static OkResponse auth(Connection connection, Event authEvent) {
        connection.client().send("[\"AUTH\",%s]".formatted(JsonWriter.toJson(authEvent)));
        OkResponse ok = connection.client().next(Response::hasOk).getOk();
        assertThat(ok.getEventId(), is(authEvent.getId()));
        return ok;
    }

    private Event authEvent(Signer signer, String challenge) {
        return MoreEvents.finalize(signer, Nip42.createAuthEvent(signer.getPublicKey(), challenge, relayUri));
    }

    private static OkResponse publishProtected(Connection connection, Signer signer) {
        Event event = MoreEvents.finalize(signer, Nip70.protect(Nip1.createTextNote(signer.getPublicKey(), "GM")));
        connection.client().send(event);
        return connection.client().next(Response::hasOk).getOk();
    }

    // NIP-42: "Clients MAY provide signed events from multiple pubkeys in a sequence of AUTH messages. Relays MUST
    // treat all pubkeys as authenticated accordingly."
    @Test
    void itShouldAuthenticateMultiplePubkeys() {
        Signer signer0 = SimpleSigner.random();
        Signer signer1 = SimpleSigner.random();
        try (Connection connection = connect()) {
            assertThat(auth(connection, authEvent(signer0, connection.challenge())).getSuccess(), is(true));
            assertThat(auth(connection, authEvent(signer1, connection.challenge())).getSuccess(), is(true));

            assertThat(publishProtected(connection, signer0).getSuccess(), is(true));
            assertThat(publishProtected(connection, signer1).getSuccess(), is(true));
        }
    }

    @Test
    void itShouldKeepAuthenticationsOnFailedAttempts() {
        Signer signer0 = SimpleSigner.random();
        Signer signer1 = SimpleSigner.random();
        try (Connection connection = connect()) {
            assertThat(auth(connection, authEvent(signer0, connection.challenge())).getSuccess(), is(true));
            assertThat(auth(connection, authEvent(signer1, "wrong-challenge")).getSuccess(), is(false));

            assertThat(publishProtected(connection, signer0).getSuccess(), is(true));
        }
    }

    // NIP-42: relays must ensure "that the "challenge" tag matches the challenge sent before"
    @Test
    void itShouldRejectWrongChallenge() {
        Signer signer = SimpleSigner.random();
        try (Connection connection = connect()) {
            OkResponse ok = auth(connection, authEvent(signer, "wrong-challenge"));
            assertThat(ok.getSuccess(), is(false));
            assertThat(ok.getMessage(), startsWith("invalid: "));
        }
    }

    // NIP-42: relays must ensure "that the event created_at is close (e.g. within ~10 minutes) of the current time"
    @Test
    void itShouldRejectAuthEventsWithStaleTimestamp() {
        Signer signer = SimpleSigner.random();
        try (Connection connection = connect()) {
            Event stale = MoreEvents.finalize(signer, Nip42.createAuthEvent(signer.getPublicKey(), connection.challenge(), relayUri)
                    .setCreatedAt(Instant.now().minusSeconds(3_600).getEpochSecond()));

            OkResponse ok = auth(connection, stale);
            assertThat(ok.getSuccess(), is(false));
            assertThat(ok.getMessage(), startsWith("invalid: "));
            assertThat(publishProtected(connection, signer).getSuccess(), is(false));
        }
    }

    // NIP-42: relays must ensure "that the "relay" tag matches the relay URL"
    @Test
    void itShouldRejectAuthEventsForOtherRelays() {
        Signer signer = SimpleSigner.random();
        try (Connection connection = connect()) {
            Event otherRelay = MoreEvents.finalize(signer, Nip42.createAuthEvent(signer.getPublicKey(), connection.challenge(),
                    RelayUri.parse("wss://relay.example.com")));

            OkResponse ok = auth(connection, otherRelay);
            assertThat(ok.getSuccess(), is(false));
            assertThat(ok.getMessage(), startsWith("invalid: "));
        }
    }

    // NIP-42 "restricted: " - "for when a client has already performed AUTH but the key used to perform it is still not
    // allowed by the relay". NIP-70: only the author may publish a protected event.
    @Test
    void itShouldRestrictProtectedEventsToTheirAuthor() {
        Signer author = SimpleSigner.random();
        Signer other = SimpleSigner.random();
        try (Connection connection = connect()) {
            assertThat(auth(connection, authEvent(other, connection.challenge())).getSuccess(), is(true));

            OkResponse ok = publishProtected(connection, author);
            assertThat(ok.getSuccess(), is(false));
            assertThat(ok.getMessage(), startsWith("restricted: "));
        }
    }

    // NIP-42: "AUTH messages sent by clients MUST be answered with an OK message"
    @Test
    void itShouldAnswerInvalidAuthEventsWithOk() {
        Signer signer = SimpleSigner.random();
        try (Connection connection = connect()) {
            Event invalid = authEvent(signer, connection.challenge()).toBuilder().setContent("changed").build();

            OkResponse ok = auth(connection, invalid);
            assertThat(ok.getSuccess(), is(false));
            assertThat(ok.getMessage(), startsWith("invalid: "));
        }
    }
}
