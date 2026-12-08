package org.tbk.nostr.example.relay;

import com.github.pemistahl.lingua.api.Language;
import org.springframework.jdbc.core.JdbcTemplate;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.example.relay.domain.event.EventEntity;
import org.tbk.nostr.example.relay.domain.event.EventEntityService;
import org.tbk.nostr.example.relay.domain.event.EventEntitySpecifications;
import org.tbk.nostr.example.relay.domain.event.EventNip50MetaInfoEntity;
import org.tbk.nostr.example.relay.impl.purge.EventPurgeJob;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.nips.Nip9;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.template.NostrTemplate;
import org.tbk.nostr.util.MoreEvents;
import org.tbk.nostr.util.MoreSubscriptionIds;
import org.tbk.nostr.util.MoreTags;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.stream.IntStream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

/**
 * Tests for purging deleted and expired events, executed against all supported databases.
 */
final class NostrRelayPurgeTestBase {

    private NostrRelayPurgeTestBase() {
        throw new UnsupportedOperationException();
    }

    private static Instant now() {
        return Instant.now();
    }

    private static boolean exists(EventEntityService service, Event event) {
        return service.findById(EventId.of(event)).isPresent();
    }

    private static long count(JdbcTemplate jdbcTemplate, String table, Event event) {
        return jdbcTemplate.queryForObject("select count(*) from %s where event_id = ?".formatted(table), Long.class, EventId.of(event).toHex());
    }

    private static Event createTextNote(EventEntityService service, Signer signer, String content) {
        Event event = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), content)
                .addTags(MoreTags.named("t", "purge-test")));
        service.createEvent(event);
        return event;
    }

    static void itShouldPurgeDeletedEventsIncludingDependentRows(EventEntityService service, JdbcTemplate jdbcTemplate) {
        Signer signer = SimpleSigner.random();
        Event deleted = createTextNote(service, signer, "deleted");
        Event kept = createTextNote(service, signer, "kept");
        service.addNip50MetaInfo(new EventNip50MetaInfoEntity(EventEntity.EventEntityId.fromEvent(deleted), Language.ENGLISH, "deleted"));
        service.addNip50MetaInfo(new EventNip50MetaInfoEntity(EventEntity.EventEntityId.fromEvent(kept), Language.ENGLISH, "kept"));

        assertThat(service.markDeleted(signer.getPublicKey(), EventId.of(deleted)), hasSize(1));
        assertThat(count(jdbcTemplate, "event_tag", deleted), is(1L));
        assertThat(count(jdbcTemplate, "event_nip50_meta_info", deleted), is(1L));

        // deleted after the cutoff: must be kept
        Instant cutoff = now().minusSeconds(60);
        service.purge(cutoff, cutoff, 1_000);
        assertThat(exists(service, deleted), is(true));

        Instant future = now().plusSeconds(60);
        assertThat(service.purge(future, Instant.EPOCH, 1_000), is(greaterThanOrEqualTo(1)));

        assertThat(exists(service, deleted), is(false));
        assertThat(count(jdbcTemplate, "event_tag", deleted), is(0L));
        assertThat(count(jdbcTemplate, "event_nip50_meta_info", deleted), is(0L));

        assertThat(exists(service, kept), is(true));
        assertThat(count(jdbcTemplate, "event_tag", kept), is(1L));
        assertThat(count(jdbcTemplate, "event_nip50_meta_info", kept), is(1L));
    }

    static void itShouldPurgeExpiredEvents(EventEntityService service) {
        Signer signer = SimpleSigner.random();
        Event expired = createTextNote(service, signer, "expired");
        Event expiresLater = createTextNote(service, signer, "expires later");
        Event neverExpires = createTextNote(service, signer, "never expires");

        Instant now = now();
        service.markExpiresAt(EventId.of(expired), now.minusSeconds(10));
        service.markExpiresAt(EventId.of(expiresLater), now.plusSeconds(3_600));

        assertThat(service.purge(Instant.EPOCH, now, 1_000), is(greaterThanOrEqualTo(1)));

        assertThat(exists(service, expired), is(false));
        assertThat(exists(service, expiresLater), is(true));
        assertThat(exists(service, neverExpires), is(true));
    }

    static void itShouldNeverPurgeDeletionEvents(EventEntityService service) {
        Signer signer = SimpleSigner.random();
        Event event = createTextNote(service, signer, "deleted");
        Event deletionEvent = MoreEvents.finalize(signer, Nip9.createDeletionEventForEvent(event));
        service.createEvent(deletionEvent);

        // deletion events are never marked as deleted ...
        assertThat(service.markDeleted(signer.getPublicKey(), EventEntitySpecifications.hasPubkey(signer.getPublicKey())), contains(EventId.of(event)));
        // ... and must not be purged even if expired
        service.markExpiresAt(EventId.of(deletionEvent), now().minusSeconds(10));

        Instant future = now().plusSeconds(60);
        service.purge(future, future, 1_000);

        assertThat(exists(service, event), is(false));
        assertThat(exists(service, deletionEvent), is(true));
    }

    static void itShouldPurgeInBatches(EventEntityService service) {
        Signer signer = SimpleSigner.random();
        List<Event> events = IntStream.range(0, 5)
                .mapToObj(i -> createTextNote(service, signer, "GM" + i))
                .toList();
        service.markDeleted(signer.getPublicKey(), EventEntitySpecifications.hasPubkey(signer.getPublicKey()));

        Instant future = now().plusSeconds(60);
        assertThat("respects the limit", service.purge(future, future, 2), is(2));

        // the job runs batches until no more events are found
        Clock clock = Clock.fixed(future, ZoneOffset.UTC);
        long purged = new EventPurgeJob(service, Duration.ZERO, 2, clock).purge();
        assertThat(purged, is(greaterThanOrEqualTo(3L)));

        events.forEach(it -> assertThat(exists(service, it), is(false)));
    }

    /**
     * An addressable event deleted via its coordinates ("a" tag) must stay deleted, even after it has been
     * purged and is published again.
     */
    static void itShouldNotAcceptPurgedEventDeletedByCoordinatesAgain(NostrTemplate nostrTemplate, EventEntityService service) {
        Signer signer = SimpleSigner.random();
        String dTag = "purge-test-" + System.nanoTime();
        Instant createdAt = now().minusSeconds(60);
        Event addressable = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "addressable", dTag)
                .setCreatedAt(createdAt.getEpochSecond()));
        Event replaceable = MoreEvents.finalize(signer, Nip1.createReplaceableEvent(signer.getPublicKey(), "replaceable")
                .setCreatedAt(createdAt.getEpochSecond()));

        send(nostrTemplate, addressable);
        send(nostrTemplate, replaceable);
        send(nostrTemplate, MoreEvents.finalize(signer, Nip9.createDeletionEventForAddressableEvent(signer.getPublicKey(), addressable.getKind(), dTag)));
        send(nostrTemplate, MoreEvents.finalize(signer, Nip9.createDeletionEventForReplaceableEvent(signer.getPublicKey(), replaceable.getKind())));

        // deletion is handled asynchronously
        awaitDeleted(service, addressable);
        Instant future = now().plusSeconds(60);
        service.purge(future, future, 1_000);
        assertThat(exists(service, addressable), is(false));

        send(nostrTemplate, addressable);
        send(nostrTemplate, replaceable);
        awaitDeleted(service, addressable);
        awaitDeleted(service, replaceable);

        Filter filter = Filter.newBuilder()
                .addAuthors(addressable.getPubkey())
                .addKinds(addressable.getKind())
                .addKinds(replaceable.getKind())
                .build();
        List<Event> events = nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(filter)
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(10))
                .orElseThrow();
        assertThat(events, is(empty()));

        // newer versions published after the deletion must still be accepted
        Event newerAddressable = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "newer", dTag)
                .setCreatedAt(now().plusSeconds(10).getEpochSecond()));
        send(nostrTemplate, newerAddressable);
        assertThat(service.findById(EventId.of(newerAddressable)).orElseThrow().isDeleted(), is(false));
    }

    private static void send(NostrTemplate nostrTemplate, Event event) {
        OkResponse ok = nostrTemplate.send(event)
                .blockOptional(Duration.ofSeconds(10))
                .orElseThrow();
        assertThat(ok.getMessage(), ok.getSuccess(), is(true));
    }

    private static void awaitDeleted(EventEntityService service, Event event) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (System.nanoTime() < deadline) {
            if (service.findById(EventId.of(event)).map(EventEntity::isDeleted).orElse(false)) {
                return;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("Event has not been marked as deleted: " + EventId.of(event).toHex());
    }
}
