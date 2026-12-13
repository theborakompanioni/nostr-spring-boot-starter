package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.base.RelayUri;

/**
 * Without {@code org.tbk.nostr.relay.hosts}: every request to vanish is applied.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "sqlite-test"})
class NostrRelayNip62SqliteTest {

    @Autowired
    private RelayUri relayUri;

    @Test
    void itShouldDeleteEverythingOfTheAuthor() {
        NostrRelayNip62TestBase.itShouldDeleteEverythingOfTheAuthor(relayUri, NostrRelayNip62TestBase.ALL_RELAYS);
    }

    // the relay does not know its hosts: like a client, it applies requests addressed to any relay
    @Test
    void itShouldApplyRequestsToOtherRelays() {
        NostrRelayNip62TestBase.itShouldDeleteEverythingOfTheAuthor(relayUri, "wss://elsewhere.example.com");
    }

    @Test
    void itShouldNotServeRequestsToVanish() {
        NostrRelayNip62TestBase.itShouldNotServeRequestsToVanish(relayUri);
    }

    @Test
    void itShouldDeleteGiftWrapsUpToTheRequest() {
        NostrRelayNip62TestBase.itShouldDeleteGiftWrapsUpToTheRequest(relayUri);
    }

    @Test
    void itShouldRefuseRequestsWithoutRelay() {
        NostrRelayNip62TestBase.itShouldRefuseRequestsWithoutRelay(relayUri);
    }

    @Test
    void itShouldRefuseRequestsFromTheFuture() {
        NostrRelayNip62TestBase.itShouldRefuseRequestsFromTheFuture(relayUri);
    }
}
