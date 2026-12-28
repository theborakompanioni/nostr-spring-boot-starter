package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.template.NostrTemplate;

abstract class NostrRelayPurgeTests {

    @Autowired
    private NostrTemplate nostrTemplate;

    @Autowired
    private EventStore eventStore;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void itShouldRemoveDeletedEventsKeepingDeletionRequests() {
        NostrRelayPurgeTestBase.itShouldRemoveDeletedEventsKeepingDeletionRequests(nostrTemplate, eventStore, jdbcTemplate);
    }

    @Test
    void itShouldPurgeExpiredEvents() {
        NostrRelayPurgeTestBase.itShouldPurgeExpiredEvents(eventStore, jdbcTemplate);
    }

    @Test
    void itShouldNeverPurgeDeletionEvents() {
        NostrRelayPurgeTestBase.itShouldNeverPurgeDeletionEvents(nostrTemplate, eventStore, jdbcTemplate);
    }

    @Test
    void itShouldPurgeAllExpiredEvents() {
        NostrRelayPurgeTestBase.itShouldPurgeAllExpiredEvents(eventStore, jdbcTemplate);
    }

    @Test
    void itShouldNotAcceptPurgedEventsAgain() {
        NostrRelayPurgeTestBase.itShouldNotAcceptPurgedEventsAgain(nostrTemplate, eventStore, jdbcTemplate);
    }

    @Test
    void itShouldNotAcceptPurgedOlderVersionOfReplaceableEventAgain() {
        NostrRelayPurgeTestBase.itShouldNotAcceptPurgedOlderVersionOfReplaceableEventAgain(nostrTemplate, jdbcTemplate);
    }

    @Test
    void itShouldKeepCurrentReplaceableEventWhenSentAgain() {
        NostrRelayPurgeTestBase.itShouldKeepCurrentReplaceableEventWhenSentAgain(nostrTemplate, jdbcTemplate);
    }

    @Test
    void itShouldAcceptNewerVersionAfterDeletionByCoordinates() {
        NostrRelayPurgeTestBase.itShouldAcceptNewerVersionAfterDeletionByCoordinates(nostrTemplate, jdbcTemplate);
    }
}
