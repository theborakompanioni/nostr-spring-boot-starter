package org.tbk.nostr.example.relay;

import com.github.pemistahl.lingua.api.Language;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.EntityNotFoundException;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.example.relay.domain.event.EventEntity;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.example.relay.domain.event.EventEntityService;
import org.tbk.nostr.example.relay.domain.event.EventEntitySpecifications;
import org.tbk.nostr.example.relay.domain.event.EventNip50MetaInfoEntity;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.util.MoreEvents;
import org.tbk.nostr.util.MoreTags;

import java.time.Instant;
import java.util.List;
import java.util.stream.IntStream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Verifies the number of SQL statements needed to answer REQ filters,
 * e.g. that no "count" query is issued and tags are not loaded one-by-one (N+1).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "query-stats-test"})
class NostrRelayQueryStatementsTest {

    private static final int EVENT_COUNT = 10;

    @Autowired
    private EventEntityService eventEntityService;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    private Statistics statistics;

    private Signer signer;

    @BeforeEach
    void setUp() {
        this.statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        this.signer = SimpleSigner.random();

        IntStream.range(0, EVENT_COUNT).forEach(i -> {
            Event event = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM" + i)
                    .setCreatedAt(1_000_000_000L + i)
                    .addTags(MoreTags.p(signer.getPublicKey()))
                    .addTags(MoreTags.named("t", "test")));
            eventEntityService.createEvent(event);
        });
    }

    private Filter authorFilter() {
        return Filter.newBuilder()
                .addAuthors(MoreEvents.createFinalizedTextNote(signer, "").getPubkey())
                .build();
    }

    @Test
    void itShouldFetchEventsWithConstantAmountOfStatements() {
        statistics.clear();

        List<EventEntity> result = eventEntityService.findAll(List.of(authorFilter()));

        assertThat(result, hasSize(EVENT_COUNT));
        assertThat(result.getFirst().getTags(), hasSize(2));

        // 1 query for the events, 1 (batched) query for their tags - no "count" query and no N+1
        assertThat(statistics.getPrepareStatementCount(), is(2L));
    }

    @Test
    void itShouldFetchEventsWithLimitWithConstantAmountOfStatements() {
        statistics.clear();

        List<EventEntity> result = eventEntityService.findAll(List.of(authorFilter().toBuilder()
                .setLimit(EVENT_COUNT - 1)
                .build()));

        assertThat(result, hasSize(EVENT_COUNT - 1));
        assertThat(result.getFirst().getTags(), hasSize(2));

        assertThat(statistics.getPrepareStatementCount(), is(2L));
    }

    @Test
    void itShouldMarkEventsDeletedWithoutLoadingThem() {
        statistics.clear();

        List<EventId> deleted = eventEntityService.markDeleted(signer.getPublicKey(), EventEntitySpecifications.hasKind(1));
        assertThat(deleted, hasSize(EVENT_COUNT));

        // 1 query for the ids, 1 update statement
        assertThat(statistics.getEntityLoadCount(), is(0L));
        assertThat(statistics.getPrepareStatementCount(), is(2L));

        assertThat(eventEntityService.findAll(List.of(authorFilter())), is(empty()));
        assertThat(eventEntityService.findById(deleted.getFirst()).orElseThrow().isDeleted(), is(true));

        // events already marked as deleted are not marked again
        assertThat(eventEntityService.markDeleted(signer.getPublicKey(), EventEntitySpecifications.hasKind(1)), is(empty()));
    }

    @Test
    void itShouldMarkEventsDeletedOnlyOfGivenAuthor() {
        Signer otherSigner = SimpleSigner.random();
        Event otherEvent = MoreEvents.createFinalizedTextNote(otherSigner, "GM");
        eventEntityService.createEvent(otherEvent);

        List<EventId> deleted = eventEntityService.markDeleted(signer.getPublicKey(), EventEntitySpecifications.hasId(otherEvent.getId()));
        assertThat(deleted, is(empty()));
        assertThat(eventEntityService.findById(EventId.of(otherEvent)).orElseThrow().isDeleted(), is(false));
    }

    @Test
    void itShouldMarkExpiresAtWithoutLoadingEvent() {
        Event event = eventEntityService.findAll(List.of(authorFilter())).getFirst().toNostrEvent();
        Instant expiresAt = Instant.ofEpochMilli(Instant.now().plusSeconds(60).toEpochMilli());

        statistics.clear();
        eventEntityService.markExpiresAt(EventId.of(event), expiresAt);

        assertThat(statistics.getEntityLoadCount(), is(0L));
        assertThat(statistics.getPrepareStatementCount(), is(1L));

        assertThat(eventEntityService.findById(EventId.of(event)).orElseThrow().getExpiresAt(), is(expiresAt));
    }

    @Test
    void itShouldFailToMarkExpiresAtOfUnknownEvent() {
        EventId unknownEventId = EventId.of(MoreEvents.createFinalizedTextNote(signer, "unknown"));
        assertThrows(EntityNotFoundException.class, () -> eventEntityService.markExpiresAt(unknownEventId, Instant.now()));
    }

    @Test
    void itShouldAddNip50MetaInfoWithoutLoadingEvent() {
        EventEntity eventEntity = eventEntityService.findAll(List.of(authorFilter())).getFirst();

        statistics.clear();
        eventEntityService.addNip50MetaInfo(new EventNip50MetaInfoEntity(eventEntity.getId(), Language.ENGLISH, "good morning"));

        assertThat(statistics.getEntityLoadCount(), is(0L));
        // 1 query to verify the event exists, 1 insert statement
        assertThat(statistics.getPrepareStatementCount(), is(2L));
        assertThat(statistics.getEntityInsertCount(), is(1L));
    }

    @Test
    void itShouldFailToAddNip50MetaInfoOfUnknownEvent() {
        EventEntity.EventEntityId unknownEventId = EventEntity.EventEntityId.fromEvent(MoreEvents.createFinalizedTextNote(signer, "unknown"));
        assertThrows(EntityNotFoundException.class, () -> eventEntityService.addNip50MetaInfo(
                new EventNip50MetaInfoEntity(unknownEventId, Language.ENGLISH, "good morning")));
    }
}
