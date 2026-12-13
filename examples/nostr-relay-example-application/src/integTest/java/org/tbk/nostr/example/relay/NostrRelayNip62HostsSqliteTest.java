package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;
import static org.tbk.nostr.example.relay.NostrRelayNip62TestBase.*;

/**
 * With {@code org.tbk.nostr.relay.hosts}: requests to vanish must be addressed to this relay or to all relays.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "sqlite-test", "nip62-test"})
class NostrRelayNip62HostsSqliteTest {

    @Autowired
    private RelayUri relayUri;

    // NIP-62: relays must apply requests naming their url. Compared by host: scheme, port and path do not matter.
    @Test
    void itShouldApplyRequestsNamingThisRelay() {
        for (String relay : List.of(relayUri.getUri().toString(), "wss://localhost", "wss://LOCALHOST:443/path")) {
            NostrRelayNip62TestBase.itShouldDeleteEverythingOfTheAuthor(relayUri, relay);
        }
    }

    // NIP-62: a request to all relays has a relay tag with the value ALL_RELAYS (in uppercase).
    @Test
    void itShouldApplyRequestsToAllRelays() {
        NostrRelayNip62TestBase.itShouldDeleteEverythingOfTheAuthor(relayUri, ALL_RELAYS);
    }

    @Test
    void itShouldRefuseRequestsToOtherRelays() {
        Signer signer = SimpleSigner.random();
        long now = now();
        Event note = note(signer, "note", now - 100);

        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            assertThat(publish(client, note).getSuccess(), is(true));

            OkResponse refused = publish(client, vanish(signer, now, "wss://elsewhere.example.com", "wss://localhost.example.com"));
            assertThat(refused.getSuccess(), is(false));
            assertThat(refused.getMessage(), is("blocked: Request to vanish is not addressed to this relay."));
            assertThat(queryAuthor(client, signer), contains(note));
            assertThat(publish(client, note(signer, "still welcome", now - 50)).getSuccess(), is(true));
        }
    }

    @Test
    void itShouldApplyRequestsIfAnyRelayMatches() {
        Signer signer = SimpleSigner.random();
        long now = now();

        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            assertThat(publish(client, note(signer, "note", now - 100)).getSuccess(), is(true));
            assertThat(publish(client, vanish(signer, now, "wss://elsewhere.example.com", "not a relay", "wss://localhost")).getSuccess(), is(true));
            assertThat(queryAuthor(client, signer).isEmpty(), is(true));
        }
    }

    @Test
    void itShouldRefuseRequestsWithoutRelay() {
        NostrRelayNip62TestBase.itShouldRefuseRequestsWithoutRelay(relayUri);
    }

    // 23 events in chunks of 5
    @Test
    void itShouldDeleteAuthorsWithManyEvents() {
        NostrRelayNip62TestBase.itShouldDeleteAuthorsWithManyEvents(relayUri, 23);
    }
}
