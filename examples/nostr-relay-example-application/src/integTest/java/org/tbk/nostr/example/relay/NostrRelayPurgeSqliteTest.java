package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.example.relay.domain.event.EventEntityService;
import org.tbk.nostr.template.NostrTemplate;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "sqlite-test"})
class NostrRelayPurgeSqliteTest {

    @Autowired
    private NostrTemplate nostrTemplate;

    @Autowired
    private EventEntityService eventEntityService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    void itShouldPurgeDeletedEventsKeepingTombstones() {
        NostrRelayPurgeTestBase.itShouldPurgeDeletedEventsKeepingTombstones(eventEntityService, jdbcTemplate);
    }

    @Test
    void itShouldPurgeExpiredEvents() {
        NostrRelayPurgeTestBase.itShouldPurgeExpiredEvents(eventEntityService);
    }

    @Test
    void itShouldNeverPurgeDeletionEvents() {
        NostrRelayPurgeTestBase.itShouldNeverPurgeDeletionEvents(eventEntityService);
    }

    @Test
    void itShouldPurgeInBatches() {
        NostrRelayPurgeTestBase.itShouldPurgeInBatches(eventEntityService);
    }

    @Test
    void itShouldPurgeFullBatchesOfEventsBothDeletedAndExpired() {
        NostrRelayPurgeTestBase.itShouldPurgeFullBatchesOfEventsBothDeletedAndExpired(eventEntityService);
    }

    @Test
    void itShouldMarkEventsWithHugeExpiration() {
        NostrRelayPurgeTestBase.itShouldMarkEventsWithHugeExpiration(eventEntityService);
    }

    @Test
    void itShouldNotAcceptPurgedEventsAgain() {
        NostrRelayPurgeTestBase.itShouldNotAcceptPurgedEventsAgain(nostrTemplate, eventEntityService);
    }

    @Test
    void itShouldNotAcceptPurgedOlderVersionOfReplaceableEventAgain() {
        NostrRelayPurgeTestBase.itShouldNotAcceptPurgedOlderVersionOfReplaceableEventAgain(nostrTemplate, eventEntityService);
    }

    @Test
    void itShouldKeepCurrentReplaceableEventWhenSentAgain() {
        NostrRelayPurgeTestBase.itShouldKeepCurrentReplaceableEventWhenSentAgain(nostrTemplate, eventEntityService);
    }

    @Test
    void itShouldAcceptNewerVersionAfterDeletionByCoordinates() {
        NostrRelayPurgeTestBase.itShouldAcceptNewerVersionAfterDeletionByCoordinates(nostrTemplate, eventEntityService);
    }
}
