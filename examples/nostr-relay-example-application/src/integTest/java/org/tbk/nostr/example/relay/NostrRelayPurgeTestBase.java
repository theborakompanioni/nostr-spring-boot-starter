package org.tbk.nostr.example.relay;

import org.springframework.jdbc.core.JdbcTemplate;
import org.tbk.nostr.example.relay.impl.purge.EventPurgeJob;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.nips.Nip9;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.IngestResult;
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
 * Tests for removing deleted and expired events, executed against all supported databases.
 */
final class NostrRelayPurgeTestBase {
    // events expire shortly after they have been stored
    private static final Duration EXPIRES_IN = Duration.ofSeconds(2);

    private NostrRelayPurgeTestBase() {
        throw new UnsupportedOperationException();
    }

    private static Instant now() {
        return Instant.now();
    }

    private static long future() {
        return now().plusSeconds(60).getEpochSecond();
    }

    private static boolean isStored(JdbcTemplate jdbcTemplate, Event event) {
        return jdbcTemplate.queryForObject("select count(*) from event where id = ?", Long.class, (Object) event.getId().toByteArray()) > 0;
    }

    private static List<Event> findByTag(EventStore store, String value) {
        return store.query(List.of(Filter.newBuilder()
                        .addTags(TagFilter.newBuilder().setName("t").addValues(value))
                        .build())).stream()
                .map(it -> it.toEvent())
                .toList();
    }

    private static Event textNote(Signer signer, String content, String tagValue) {
        return MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), content)
                .addTags(MoreTags.named("t", tagValue)));
    }

    private static Event expiring(Signer signer, Event.Builder event, Instant expiresAt) {
        return MoreEvents.finalize(signer, event.addTags(MoreTags.named("expiration", String.valueOf(expiresAt.getEpochSecond()))));
    }

    private static void store(EventStore store, Event event) {
        assertThat(store.ingest(event).status(), is(IngestResult.Status.STORED));
    }

    private static void awaitExpired(Instant expiresAt) {
        try {
            Thread.sleep(Math.max(0, Duration.between(now(), expiresAt.plusSeconds(1)).toMillis()));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /**
     * Deleted events are removed when the deletion request is stored: the deletion request is what remains.
     */
    static void itShouldRemoveDeletedEventsKeepingDeletionRequests(NostrTemplate nostrTemplate, EventStore store, JdbcTemplate jdbcTemplate) {
        Signer signer = SimpleSigner.random();
        String tagValue = "purge-test-" + System.nanoTime();
        Event deleted = textNote(signer, "deleted", tagValue);
        Event kept = textNote(signer, "kept", tagValue);
        List.of(deleted, kept).forEach(it -> assertThat(send(nostrTemplate, it).getSuccess(), is(true)));
        assertThat(findByTag(store, tagValue), containsInAnyOrder(deleted, kept));

        Event deletion = MoreEvents.finalize(signer, Nip9.createDeletionEventForEvent(deleted));
        assertThat(send(nostrTemplate, deletion).getSuccess(), is(true));

        assertThat(isStored(jdbcTemplate, deleted), is(false));
        assertThat(isStored(jdbcTemplate, deletion), is(true));
        // the tags of the deleted event are not indexed anymore
        assertThat(findByTag(store, tagValue), contains(kept));

        store.purgeExpired(future(), 1_000);
        assertThat(isStored(jdbcTemplate, deletion), is(true));
        assertThat(findByTag(store, tagValue), contains(kept));
    }

    static void itShouldPurgeExpiredEvents(EventStore store, JdbcTemplate jdbcTemplate) {
        Signer signer = SimpleSigner.random();
        String tagValue = "purge-test-" + System.nanoTime();
        Instant expiresAt = now().plus(EXPIRES_IN);

        Event expired = expiring(signer, textNote(signer, "expired", tagValue).toBuilder(), expiresAt);
        Event expiresLater = expiring(signer, textNote(signer, "expires later", tagValue).toBuilder(), now().plusSeconds(3_600));
        Event neverExpires = textNote(signer, "never expires", tagValue);
        List.of(expired, expiresLater, neverExpires).forEach(it -> store(store, it));

        awaitExpired(expiresAt);

        // expired events are not served, but kept for the retention period
        assertThat(findByTag(store, tagValue), containsInAnyOrder(expiresLater, neverExpires));
        store.purgeExpired(expiresAt.minusSeconds(60).getEpochSecond(), 1_000);
        assertThat(isStored(jdbcTemplate, expired), is(true));

        assertThat(store.purgeExpired(now().getEpochSecond(), 1_000), is(greaterThanOrEqualTo(1)));

        assertThat(isStored(jdbcTemplate, expired), is(false));
        assertThat(isStored(jdbcTemplate, expiresLater), is(true));
        assertThat(isStored(jdbcTemplate, neverExpires), is(true));
        assertThat(findByTag(store, tagValue), containsInAnyOrder(expiresLater, neverExpires));
    }

    /**
     * A deletion request keeps refusing the events it deleted, even after it expired.
     */
    static void itShouldNeverPurgeDeletionEvents(NostrTemplate nostrTemplate, EventStore store, JdbcTemplate jdbcTemplate) {
        Signer signer = SimpleSigner.random();
        Event event = textNote(signer, "deleted", "purge-test");
        store(store, event);

        Instant expiresAt = now().plus(EXPIRES_IN);
        Event deletionEvent = expiring(signer, Nip9.createDeletionEventForEvent(event), expiresAt);
        store(store, deletionEvent);
        assertThat(isStored(jdbcTemplate, event), is(false));

        awaitExpired(expiresAt);
        store.purgeExpired(future(), 1_000);

        assertThat(isStored(jdbcTemplate, deletionEvent), is(true));
        assertThat(store.isDeleted(event), is(true));
        assertNotStoredAgain(send(nostrTemplate, event));
        assertThat(isStored(jdbcTemplate, event), is(false));
    }

    static void itShouldPurgeInBatches(EventStore store, JdbcTemplate jdbcTemplate) {
        Signer signer = SimpleSigner.random();
        Instant expiresAt = now().plus(EXPIRES_IN);
        List<Event> events = IntStream.range(0, 5)
                .mapToObj(i -> expiring(signer, textNote(signer, "GM" + i, "purge-test").toBuilder(), expiresAt))
                .toList();
        events.forEach(it -> store(store, it));

        awaitExpired(expiresAt);

        assertThat("respects the limit", store.purgeExpired(future(), 2), is(2));

        // the job runs batches until no more events are found
        Clock clock = Clock.fixed(Instant.ofEpochSecond(future()), ZoneOffset.UTC);
        long purged = new EventPurgeJob(store, Duration.ZERO, 2, clock).purge();
        assertThat(purged, is(greaterThanOrEqualTo(3L)));

        events.forEach(it -> assertThat(isStored(jdbcTemplate, it), is(false)));
    }

    /**
     * Removed events (deleted via id or coordinates, or expired) must not be accepted (and served) again.
     */
    static void itShouldNotAcceptPurgedEventsAgain(NostrTemplate nostrTemplate, EventStore store, JdbcTemplate jdbcTemplate) {
        Signer signer = SimpleSigner.random();
        Instant createdAt = now().minusSeconds(60);
        Instant expiresAt = now().plus(EXPIRES_IN);

        Event textNote = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "deleted by id")
                .setCreatedAt(createdAt.getEpochSecond()));
        String dTag = "purge-test-" + System.nanoTime();
        Event addressable = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "addressable", dTag)
                .setCreatedAt(createdAt.getEpochSecond()));
        Event replaceable = MoreEvents.finalize(signer, Nip1.createReplaceableEvent(signer.getPublicKey(), "replaceable")
                .setCreatedAt(createdAt.getEpochSecond()));
        Event expiring = expiring(signer, Nip1.createTextNote(signer.getPublicKey(), "expired")
                .setCreatedAt(createdAt.getEpochSecond()), expiresAt);

        List.of(textNote, addressable, replaceable, expiring).forEach(it -> assertThat(send(nostrTemplate, it).getSuccess(), is(true)));

        assertThat(send(nostrTemplate, MoreEvents.finalize(signer, Nip9.createDeletionEventForEvent(textNote))).getSuccess(), is(true));
        assertThat(send(nostrTemplate, MoreEvents.finalize(signer, Nip9.createDeletionEventForAddressableEvent(signer.getPublicKey(), addressable.getKind(), dTag))).getSuccess(), is(true));
        assertThat(send(nostrTemplate, MoreEvents.finalize(signer, Nip9.createDeletionEventForReplaceableEvent(signer.getPublicKey(), replaceable.getKind()))).getSuccess(), is(true));

        awaitExpired(expiresAt);
        store.purgeExpired(future(), 1_000);

        List.of(textNote, addressable, replaceable, expiring).forEach(it -> assertThat(isStored(jdbcTemplate, it), is(false)));

        for (Event event : List.of(textNote, addressable, replaceable, expiring)) {
            assertNotStoredAgain(send(nostrTemplate, event));
            assertThat(isStored(jdbcTemplate, event), is(false));
        }
        assertThat(fetchByAuthor(nostrTemplate, signer), is(empty()));
    }

    /**
     * An older version of a replaceable event must not be accepted again - even if the newer version has been
     * deleted afterwards.
     */
    static void itShouldNotAcceptPurgedOlderVersionOfReplaceableEventAgain(NostrTemplate nostrTemplate, JdbcTemplate jdbcTemplate) {
        Signer signer = SimpleSigner.random();
        Instant createdAt = now().minusSeconds(60);

        Event v1 = MoreEvents.finalize(signer, Nip1.createReplaceableEvent(signer.getPublicKey(), "v1")
                .setCreatedAt(createdAt.getEpochSecond()));
        Event v2 = MoreEvents.finalize(signer, Nip1.createReplaceableEvent(signer.getPublicKey(), "v2")
                .setCreatedAt(createdAt.getEpochSecond() + 1));

        assertThat(send(nostrTemplate, v1).getSuccess(), is(true));
        assertThat(send(nostrTemplate, v2).getSuccess(), is(true));
        assertThat("v1 has been replaced", isStored(jdbcTemplate, v1), is(false));

        // delete v2 by its id
        assertThat(send(nostrTemplate, MoreEvents.finalize(signer, Nip9.createDeletionEventForEvent(v2))).getSuccess(), is(true));
        assertThat(isStored(jdbcTemplate, v2), is(false));

        assertNotStoredAgain(send(nostrTemplate, v1));
        assertThat(isStored(jdbcTemplate, v1), is(false));
        assertThat(fetchByAuthor(nostrTemplate, signer).stream().filter(it -> it.getKind() == v1.getKind()).toList(), is(empty()));
    }

    /**
     * Sending the current version of a replaceable event again must not delete it.
     */
    static void itShouldKeepCurrentReplaceableEventWhenSentAgain(NostrTemplate nostrTemplate, JdbcTemplate jdbcTemplate) {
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
            assertThat(isStored(jdbcTemplate, event), is(true));
        }

        assertThat(fetchByAuthor(nostrTemplate, signer), containsInAnyOrder(replaceable, addressable));
    }

    /**
     * Newer versions of an event deleted via its coordinates must still be accepted.
     */
    static void itShouldAcceptNewerVersionAfterDeletionByCoordinates(NostrTemplate nostrTemplate, JdbcTemplate jdbcTemplate) {
        Signer signer = SimpleSigner.random();
        String dTag = "newer-" + System.nanoTime();
        Event addressable = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "old", dTag)
                .setCreatedAt(now().minusSeconds(60).getEpochSecond()));

        assertThat(send(nostrTemplate, addressable).getSuccess(), is(true));
        assertThat(send(nostrTemplate, MoreEvents.finalize(signer, Nip9.createDeletionEventForAddressableEvent(signer.getPublicKey(), addressable.getKind(), dTag))).getSuccess(), is(true));
        assertThat(isStored(jdbcTemplate, addressable), is(false));

        Event newer = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "newer", dTag)
                .setCreatedAt(now().plusSeconds(10).getEpochSecond()));
        assertThat(send(nostrTemplate, newer).getSuccess(), is(true));
        assertThat(isStored(jdbcTemplate, newer), is(true));
    }

    private static List<Event> fetchByAuthor(NostrTemplate nostrTemplate, Signer signer) {
        Filter filter = Filter.newBuilder()
                .setAuthors(IdList.newBuilder().addValues(MoreEvents.createFinalizedTextNote(signer, "").getPubkey()))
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
