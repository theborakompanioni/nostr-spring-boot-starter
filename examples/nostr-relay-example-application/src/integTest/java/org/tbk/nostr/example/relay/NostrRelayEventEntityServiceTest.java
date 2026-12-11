package org.tbk.nostr.example.relay;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.example.relay.domain.event.EventEntityService;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.IdList;
import org.tbk.nostr.util.MoreEvents;

import javax.sql.DataSource;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test"})
class NostrRelayEventEntityServiceTest {

    @Autowired
    private EventEntityService eventEntityService;

    @Autowired
    private DataSource dataSource;

    @Test
    void itShouldNotApplySqliteSpecificConnectionInitSql() throws SQLException {
        assertThat(dataSource.unwrap(HikariDataSource.class).getConnectionInitSql(), is(nullValue()));
    }

    @Test
    void itShouldNotMarkAnyEventDeletedWhenGivenNoEventIdsOrUris() {
        Signer signer = SimpleSigner.random();
        Event event = MoreEvents.createFinalizedTextNote(signer, "GM");
        eventEntityService.createEvent(event);

        assertThat(eventEntityService.markDeletedByEventIds(signer.getPublicKey(), List.of()), is(empty()));
        assertThat(eventEntityService.markDeletedByEventUris(signer.getPublicKey(), List.of(), Instant.now()), is(empty()));

        assertThat(eventEntityService.findById(EventId.of(event)).orElseThrow().isDeleted(), is(false));
    }

    // NIP-01: a limit of zero means no stored events; filters without a limit get the default limit
    @Test
    void itShouldFindNoEventsForFiltersWithLimitZero() {
        Signer signer = SimpleSigner.random();
        Event event = MoreEvents.createFinalizedTextNote(signer, "GM");
        eventEntityService.createEvent(event);

        Filter byAuthor = Filter.newBuilder()
                .setAuthors(IdList.newBuilder().addValues(event.getPubkey()))
                .build();

        assertThat(eventEntityService.findAll(List.of(byAuthor)), hasSize(1));
        assertThat(eventEntityService.findAllIds(List.of(byAuthor)), hasSize(1));
        assertThat(eventEntityService.findAll(List.of(byAuthor.toBuilder().setLimit(0).build())), is(empty()));
        assertThat(eventEntityService.findAllIds(List.of(byAuthor.toBuilder().setLimit(0).build())), is(empty()));
    }

    // NIP-40: the expiration must be stored atomically with the event (a separate update might fail afterwards)
    @Test
    void itShouldStoreExpirationWhenCreatingEvent() {
        Signer signer = SimpleSigner.random();
        Instant expiresAt = Instant.now().plusSeconds(3600).truncatedTo(java.time.temporal.ChronoUnit.SECONDS);
        Event event = MoreEvents.finalize(signer, org.tbk.nostr.nips.Nip40.expire(
                org.tbk.nostr.nips.Nip1.createTextNote(signer.getPublicKey(), "GM"), expiresAt));

        eventEntityService.createEvent(event);

        org.tbk.nostr.example.relay.domain.event.EventEntity stored = eventEntityService
                .findById(org.tbk.nostr.example.relay.domain.event.EventEntity.EventEntityId.fromEvent(event))
                .orElseThrow();
        assertThat(stored.getExpiresAt(), is(expiresAt));
    }

    // an expiration beyond the range representable in milliseconds must not prevent storing the event
    @Test
    void itShouldStoreEventWithHugeExpiration() {
        Signer signer = SimpleSigner.random();
        Event event = MoreEvents.finalize(signer, org.tbk.nostr.nips.Nip1.createTextNote(signer.getPublicKey(), "GM")
                .addTags(org.tbk.nostr.util.MoreTags.named("expiration", String.valueOf(Instant.MAX.getEpochSecond()))));

        eventEntityService.createEvent(event);

        org.tbk.nostr.example.relay.domain.event.EventEntity stored = eventEntityService
                .findById(org.tbk.nostr.example.relay.domain.event.EventEntity.EventEntityId.fromEvent(event))
                .orElseThrow();
        assertThat(stored.getExpiresAt(), is(Instant.ofEpochMilli(Long.MAX_VALUE)));
    }
}
