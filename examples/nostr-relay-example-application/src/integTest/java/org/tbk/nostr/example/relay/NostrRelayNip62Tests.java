package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.tbk.nostr.base.RelayUri;

/**
 * Without {@code org.tbk.nostr.relay.hosts}: only requests to vanish addressed to all relays are applied.
 */
abstract class NostrRelayNip62Tests {

    @Autowired
    private RelayUri relayUri;

    @Test
    void itShouldDeleteEverythingOfTheAuthor() {
        NostrRelayNip62TestBase.itShouldDeleteEverythingOfTheAuthor(relayUri, NostrRelayNip62TestBase.ALL_RELAYS);
    }

    // the relay does not know its hosts: it cannot tell whether a request names it
    @Test
    void itShouldRefuseRequestsNamingARelay() {
        NostrRelayNip62TestBase.itShouldRefuseRequestsToOtherRelays(relayUri, relayUri.getUri().toString(), "wss://elsewhere.example.com");
    }

    @Test
    void itShouldNotServeRequestsToVanish() {
        NostrRelayNip62TestBase.itShouldNotServeRequestsToVanish(relayUri);
    }

    @Test
    void itShouldIgnoreDeletionOfRequestsToVanish() {
        NostrRelayNip62TestBase.itShouldIgnoreDeletionOfRequestsToVanish(relayUri);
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
