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
import java.util.stream.Stream;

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

    private static Instant future() {
        return now().plusSeconds(60);
    }

    private static EventEntity find(EventEntityService service, Event event) {
        return service.findById(EventId.of(event)).orElseThrow();
    }

    private static boolean isPurged(EventEntityService service, Event event) {
        return find(service, event).isPurged();
    }

    private static long count(JdbcTemplate jdbcTemplate, String table, Event event) {
        return jdbcTemplate.queryForObject("select count(*) from %s where event_id = ?".formatted(table), Long.class, (Object) event.getId().toByteArray());
    }

    private static Event createTextNote(EventEntityService service, Signer signer, String content) {
        Event event = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), content)
                .addTags(MoreTags.named("t", "purge-test")));
        service.createEvent(event);
        return event;
    }

    static void itShouldPurgeDeletedEventsKeepingTombstones(EventEntityService service, JdbcTemplate jdbcTemplate) {
        Signer signer = SimpleSigner.random();
        Event deleted = createTextNote(service, signer, "deleted");
        Event kept = createTextNote(service, signer, "kept");
        service.addNip50MetaInfo(new EventNip50MetaInfoEntity(EventEntity.EventEntityId.fromEvent(deleted), Language.ENGLISH, "deleted"));
        service.addNip50MetaInfo(new EventNip50MetaInfoEntity(EventEntity.EventEntityId.fromEvent(kept), Language.ENGLISH, "kept"));

        assertThat(service.markDeleted(signer.getPublicKey(), EventId.of(deleted)), hasSize(1));
        assertThat(count(jdbcTemplate, "event_tag", deleted), is(1L));
        assertThat(count(jdbcTemplate, "event_nip50_meta_info", deleted), is(1L));

        // deleted after the cutoff: must not be purged yet
        Instant cutoff = now().minusSeconds(60);
        service.purge(cutoff, cutoff, 1_000);
        assertThat(isPurged(service, deleted), is(false));

        assertThat(service.purge(future(), Instant.EPOCH, 1_000), is(greaterThanOrEqualTo(1)));

        EventEntity tombstone = find(service, deleted);
        assertThat(tombstone.isPurged(), is(true));
        assertThat(tombstone.isDeleted(), is(true));
        assertThat(tombstone.getContent(), is(""));
        assertThat(tombstone.getTags(), is(empty()));
        assertThat(count(jdbcTemplate, "event_tag", deleted), is(0L));
        assertThat(count(jdbcTemplate, "event_nip50_meta_info", deleted), is(0L));

        // purged events are not purged again
        Instant purgedAt = tombstone.getPurgedAt();
        service.purge(future(), Instant.EPOCH, 1_000);
        assertThat(find(service, deleted).getPurgedAt(), is(purgedAt));

        EventEntity keptEntity = find(service, kept);
        assertThat(keptEntity.isPurged(), is(false));
        assertThat(keptEntity.getContent(), is("kept"));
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

        assertThat(isPurged(service, expired), is(true));
        assertThat(find(service, expired).getContent(), is(""));
        assertThat(isPurged(service, expiresLater), is(false));
        assertThat(isPurged(service, neverExpires), is(false));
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

        service.purge(future(), future(), 1_000);

        assertThat(isPurged(service, event), is(true));
        assertThat(isPurged(service, deletionEvent), is(false));
        assertThat(find(service, deletionEvent).getTags(), hasSize(1));
    }

    static void itShouldPurgeInBatches(EventEntityService service) {
        Signer signer = SimpleSigner.random();
        List<Event> events = IntStream.range(0, 5)
                .mapToObj(i -> createTextNote(service, signer, "GM" + i))
                .toList();
        service.markDeleted(signer.getPublicKey(), EventEntitySpecifications.hasPubkey(signer.getPublicKey()));

        Instant future = future();
        assertThat("respects the limit", service.purge(future, future, 2), is(2));

        // the job runs batches until no more events are found
        Clock clock = Clock.fixed(future, ZoneOffset.UTC);
        long purged = new EventPurgeJob(service, Duration.ZERO, 2, clock).purge();
        assertThat(purged, is(greaterThanOrEqualTo(3L)));

        events.forEach(it -> assertThat(isPurged(service, it), is(true)));
    }

    /**
     * Events both deleted and expired must not be counted twice: a batch must be full while more events are purgeable
     * (otherwise the purge job would stop early).
     */
    static void itShouldPurgeFullBatchesOfEventsBothDeletedAndExpired(EventEntityService service) {
        Signer deletedAndExpiredSigner = SimpleSigner.random();
        Signer expiredSigner = SimpleSigner.random();
        List<Event> deletedAndExpired = IntStream.range(0, 4)
                .mapToObj(i -> createTextNote(service, deletedAndExpiredSigner, "deleted and expired" + i))
                .toList();
        List<Event> expired = IntStream.range(0, 4)
                .mapToObj(i -> createTextNote(service, expiredSigner, "expired" + i))
                .toList();

        Instant now = now();
        Stream.concat(deletedAndExpired.stream(), expired.stream())
                .forEach(it -> service.markExpiresAt(EventId.of(it), now.minusSeconds(10)));
        service.markDeleted(deletedAndExpiredSigner.getPublicKey(), EventEntitySpecifications.hasPubkey(deletedAndExpiredSigner.getPublicKey()));

        Instant future = future();
        assertThat(service.purge(future, future, 6), is(6));

        new EventPurgeJob(service, Duration.ZERO, 6, Clock.fixed(future, ZoneOffset.UTC)).purge();

        Stream.concat(deletedAndExpired.stream(), expired.stream())
                .forEach(it -> assertThat(isPurged(service, it), is(true)));
    }

    /**
     * Expirations beyond the range representable in milliseconds are clamped ("never"), not rejected.
     */
    static void itShouldMarkEventsWithHugeExpiration(EventEntityService service) {
        Event event = createTextNote(service, SimpleSigner.random(), "never expires");

        service.markExpiresAt(EventId.of(event), Instant.MAX);

        assertThat(find(service, event).getExpiresAt(), is(Instant.ofEpochMilli(Long.MAX_VALUE)));
    }

    /**
     * Purged events (deleted via id or coordinates, or expired) must not be accepted (and served) again.
     */
    static void itShouldNotAcceptPurgedEventsAgain(NostrTemplate nostrTemplate, EventEntityService service) {
        Signer signer = SimpleSigner.random();
        Instant createdAt = now().minusSeconds(60);

        Event textNote = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "deleted by id")
                .setCreatedAt(createdAt.getEpochSecond()));
        String dTag = "purge-test-" + System.nanoTime();
        Event addressable = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "addressable", dTag)
                .setCreatedAt(createdAt.getEpochSecond()));
        Event replaceable = MoreEvents.finalize(signer, Nip1.createReplaceableEvent(signer.getPublicKey(), "replaceable")
                .setCreatedAt(createdAt.getEpochSecond()));
        Event expiring = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "expired")
                .setCreatedAt(createdAt.getEpochSecond()));

        List.of(textNote, addressable, replaceable, expiring).forEach(it -> assertThat(send(nostrTemplate, it).getSuccess(), is(true)));
        assertThat(send(nostrTemplate, MoreEvents.finalize(signer, Nip9.createDeletionEventForEvent(textNote))).getSuccess(), is(true));
        assertThat(send(nostrTemplate, MoreEvents.finalize(signer, Nip9.createDeletionEventForAddressableEvent(signer.getPublicKey(), addressable.getKind(), dTag))).getSuccess(), is(true));
        assertThat(send(nostrTemplate, MoreEvents.finalize(signer, Nip9.createDeletionEventForReplaceableEvent(signer.getPublicKey(), replaceable.getKind()))).getSuccess(), is(true));
        service.markExpiresAt(EventId.of(expiring), now().minusSeconds(1));

        // deletion is handled asynchronously
        awaitDeleted(service, textNote);
        awaitDeleted(service, addressable);
        awaitDeleted(service, replaceable);

        service.purge(future(), future(), 1_000);
        List.of(textNote, addressable, replaceable, expiring).forEach(it -> assertThat(isPurged(service, it), is(true)));

        for (Event event : List.of(textNote, addressable, replaceable, expiring)) {
            assertNotStoredAgain(send(nostrTemplate, event));
        }

        assertThat(fetchByAuthor(nostrTemplate, signer), is(empty()));
    }

    /**
     * An older version of a replaceable event must not be accepted again after it has been purged - even if the
     * newer version has been deleted afterwards.
     */
    static void itShouldNotAcceptPurgedOlderVersionOfReplaceableEventAgain(NostrTemplate nostrTemplate, EventEntityService service) {
        Signer signer = SimpleSigner.random();
        Instant createdAt = now().minusSeconds(60);
        Event v1 = MoreEvents.finalize(signer, Nip1.createReplaceableEvent(signer.getPublicKey(), "v1")
                .setCreatedAt(createdAt.getEpochSecond()));
        Event v2 = MoreEvents.finalize(signer, Nip1.createReplaceableEvent(signer.getPublicKey(), "v2")
                .setCreatedAt(createdAt.getEpochSecond() + 1));

        assertThat(send(nostrTemplate, v1).getSuccess(), is(true));
        assertThat(send(nostrTemplate, v2).getSuccess(), is(true));
        assertThat("v1 has been replaced", find(service, v1).isDeleted(), is(true));

        service.purge(future(), future(), 1_000);
        assertThat(isPurged(service, v1), is(true));

        // delete v2 by its id
        assertThat(send(nostrTemplate, MoreEvents.finalize(signer, Nip9.createDeletionEventForEvent(v2))).getSuccess(), is(true));
        awaitDeleted(service, v2);

        assertNotStoredAgain(send(nostrTemplate, v1));
        assertThat(fetchByAuthor(nostrTemplate, signer).stream().filter(it -> it.getKind() == v1.getKind()).toList(), is(empty()));
    }

    /**
     * Sending the current version of a replaceable event again must not delete it.
     */
    static void itShouldKeepCurrentReplaceableEventWhenSentAgain(NostrTemplate nostrTemplate, EventEntityService service) {
        Signer signer = SimpleSigner.random();
        Event replaceable = MoreEvents.finalize(signer, Nip1.createReplaceableEvent(signer.getPublicKey(), "current"));
        String dTag = "current-" + System.nanoTime();
        Event addressable = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "current", dTag));

        for (Event event : List.of(replaceable, addressable)) {
            assertThat(send(nostrTemplate, event).getSuccess(), is(true));
            OkResponse ok = send(nostrTemplate, event);
            // NIP-01: duplicates are acknowledged with "duplicate:"
            assertThat(ok.getMessage(), ok.getSuccess(), is(true));
            assertThat(ok.getMessage(), startsWith("duplicate:"));
            assertThat(find(service, event).isDeleted(), is(false));
        }

        assertThat(fetchByAuthor(nostrTemplate, signer), containsInAnyOrder(replaceable, addressable));
    }

    /**
     * Newer versions of an event deleted via its coordinates must still be accepted.
     */
    static void itShouldAcceptNewerVersionAfterDeletionByCoordinates(NostrTemplate nostrTemplate, EventEntityService service) {
        Signer signer = SimpleSigner.random();
        String dTag = "newer-" + System.nanoTime();
        Event addressable = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "old", dTag)
                .setCreatedAt(now().minusSeconds(60).getEpochSecond()));
        assertThat(send(nostrTemplate, addressable).getSuccess(), is(true));
        assertThat(send(nostrTemplate, MoreEvents.finalize(signer, Nip9.createDeletionEventForAddressableEvent(signer.getPublicKey(), addressable.getKind(), dTag))).getSuccess(), is(true));
        awaitDeleted(service, addressable);

        Event newer = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "newer", dTag)
                .setCreatedAt(now().plusSeconds(10).getEpochSecond()));
        assertThat(send(nostrTemplate, newer).getSuccess(), is(true));
        assertThat(find(service, newer).isDeleted(), is(false));
    }

    private static List<Event> fetchByAuthor(NostrTemplate nostrTemplate, Signer signer) {
        Filter filter = Filter.newBuilder()
                .addAuthors(MoreEvents.createFinalizedTextNote(signer, "").getPubkey())
                .build();
        return nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(filter)
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(10))
                .orElseThrow()
                .stream()
                .filter(it -> it.getKind() != 5)
                .toList();
    }

    private static OkResponse send(NostrTemplate nostrTemplate, Event event) {
        return nostrTemplate.send(event)
                .blockOptional(Duration.ofSeconds(10))
                .orElseThrow();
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

    /**
     * Events that have been seen before must not be stored (and served) again: either they are rejected (e.g. with
     * "blocked:", if a deletion request exists) or acknowledged as duplicates (NIP-01: "duplicate:").
     */
    private static void assertNotStoredAgain(OkResponse ok) {
        if (ok.getSuccess()) {
            assertThat(ok.getMessage(), startsWith("duplicate:"));
        } else {
            assertThat(ok.getMessage(), anyOf(startsWith("blocked:"), startsWith("duplicate:"), startsWith("invalid:")));
        }
    }
}
