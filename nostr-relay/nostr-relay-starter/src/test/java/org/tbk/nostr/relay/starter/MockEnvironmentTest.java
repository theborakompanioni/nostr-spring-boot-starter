package org.tbk.nostr.relay.starter;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.relay.NostrRelayPublisher;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.util.MoreEvents;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Ordinary tests of an application, without a server.
 */
@SpringBootTest(classes = SimplestRelayApplication.class, properties = "org.tbk.nostr.store.url=jdbc:sqlite::memory:")
class MockEnvironmentTest {

    @Autowired
    NostrRelayPublisher publisher;

    @Autowired
    EventStore store;

    @Test
    void itShouldStart() {
        Event event = MoreEvents.createFinalizedTextNote(SimpleSigner.random(), "GM");
        assertThat(publisher.publish(event).getSuccess()).isTrue();
        assertThat(store.findById(event.getId().toByteArray())).isPresent();
    }
}
