package org.tbk.nostr.example.relay;

import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.example.relay.domain.event.EventEntity;
import org.tbk.nostr.example.relay.domain.event.EventEntityService;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.util.MoreEvents;
import org.tbk.nostr.util.MoreTags;

import java.util.List;
import java.util.stream.IntStream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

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
}
