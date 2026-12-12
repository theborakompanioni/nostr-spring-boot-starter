package org.tbk.nostr.example.relay.impl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.base.EventUri;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.nips.Nip9;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.IngestResult;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.sqlite.SqliteEventStores;
import org.tbk.nostr.util.MoreEvents;

import java.time.Instant;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

class NostrSupportServiceTest {
    private static final long CREATED_AT = 1_700_000_000L;

    private final Signer signer = SimpleSigner.random();
    private final String pubkeyHex = signer.getPublicKey().value.toHex();

    private EventStore store;
    private NostrSupportService sut;

    @BeforeEach
    void setUp() {
        this.store = SqliteEventStores.open("jdbc:sqlite::memory:", StoreConfig.builder()
                .vanishEnabled(false)
                .deletionRequestsExpire(false)
                .build());
        this.sut = new NostrSupportService(store);
    }

    @AfterEach
    void tearDown() {
        store.close();
    }

    private OkResponse create(Event event) {
        return sut.createEvent(event).block();
    }

    private List<Event> findAll() {
        return sut.findAll(List.of(Filter.newBuilder().build())).collectList().block();
    }

    private Event addressable(String content, String identifier, long createdAt) {
        return MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), content, identifier)
                .setCreatedAt(createdAt));
    }

    @Test
    void itShouldAcknowledgeDuplicates() {
        Event event = MoreEvents.createFinalizedTextNote(signer, "GM");

        OkResponse first = create(event);
        assertThat(first.getSuccess(), is(true));
        assertThat(first.getMessage(), is(""));
        assertThat(first.getEventId(), is(event.getId()));

        OkResponse second = create(event);
        assertThat(second.getSuccess(), is(true));
        assertThat(second.getMessage(), is("duplicate: Already have this event."));
        assertThat(findAll(), contains(event));
    }

    @Test
    void itShouldAcknowledgeOutdatedVersionsAsDuplicates() {
        Event older = addressable("older", "id", CREATED_AT - 1);
        Event current = addressable("current", "id", CREATED_AT);
        assertThat(create(current).getSuccess(), is(true));

        OkResponse ok = create(older);
        assertThat(ok.getSuccess(), is(true));
        assertThat(ok.getMessage(), is("duplicate: A newer version of this event already exists."));
        assertThat(findAll(), contains(current));
    }

    @Test
    void itShouldRefuseDeletedEvents() {
        Event event = MoreEvents.createFinalizedTextNote(signer, "GM");
        Event deletion = MoreEvents.finalize(signer, Nip9.createDeletionEventForEvent(event));
        assertThat(create(event).getSuccess(), is(true));
        assertThat(sut.hasDeletionEvent(signer.getPublicKey(), event).block(), is(false));
        assertThat(create(deletion).getSuccess(), is(true));

        assertThat(sut.hasDeletionEvent(signer.getPublicKey(), event).block(), is(true));
        OkResponse ok = create(event);
        assertThat(ok.getSuccess(), is(false));
        assertThat(ok.getMessage(), is("blocked: This event has been deleted."));
        assertThat(findAll(), contains(deletion));
    }

    @Test
    void itShouldRefuseInvalidEvents() {
        Event event = MoreEvents.createFinalizedTextNote(signer, "GM").toBuilder().setContent("changed").build();

        OkResponse ok = create(event);
        assertThat(ok.getSuccess(), is(false));
        assertThat(ok.getMessage(), startsWith("invalid:"));
    }

    // NIP-01: "duplicate:" must only be used for events that are already stored - a client will not send the event
    // again. Events that could not be stored must be answered with "false".
    @Test
    void itShouldNotAcknowledgeEventsThatCannotBeStoredAsDuplicates() {
        Event event = MoreEvents.createFinalizedTextNote(signer, "GM");

        OkResponse ok = NostrSupportService.toOkResponse(event, new IngestResult(IngestResult.Status.FAILED, 0, "test"));
        assertThat(ok.getSuccess(), is(false));
        assertThat(ok.getMessage(), is("error: Storage error."));
    }

    @Test
    void itShouldFindTheCurrentVersionOfAnAddress() {
        Event current = addressable("current", "id", CREATED_AT);
        create(current);
        create(addressable("other", "other-id", CREATED_AT));

        assertThat(sut.findAllAfterCreatedAtInclusiveWithTag(signer.getPublicKey(), current.getKind(),
                Instant.ofEpochSecond(CREATED_AT), org.tbk.nostr.base.IndexedTag.d, "id").collectList().block(), contains(current));
        assertThat(sut.findAllAfterCreatedAtInclusiveWithTag(signer.getPublicKey(), current.getKind(),
                Instant.ofEpochSecond(CREATED_AT + 1), org.tbk.nostr.base.IndexedTag.d, "id").collectList().block(), is(empty()));
    }

    @Test
    void itShouldDeleteOnlyEventsOfTheAuthorAndNoDeletionRequests() {
        Signer other = SimpleSigner.random();
        Event own = MoreEvents.createFinalizedTextNote(signer, "own");
        Event foreign = MoreEvents.createFinalizedTextNote(other, "foreign");
        Event deletion = MoreEvents.finalize(signer, Nip9.createDeletionEventForEvent(foreign));
        List.of(own, foreign, deletion).forEach(this::create);

        sut.deleteAllByEventIds(signer.getPublicKey(), List.of()).block();
        assertThat(findAll(), hasSize(3));

        sut.deleteAllByEventIds(signer.getPublicKey(), List.of(EventId.of(own), EventId.of(foreign), EventId.of(deletion))).block();
        assertThat(findAll(), containsInAnyOrder(foreign, deletion));
    }

    @Test
    void itShouldDeleteByAddressUpToTheGivenTime() {
        Signer other = SimpleSigner.random();
        Event own = addressable("own", "id", CREATED_AT);
        Event foreign = MoreEvents.finalize(other, Nip1.createAddressableEvent(other.getPublicKey(), "foreign", "id")
                .setCreatedAt(CREATED_AT));
        List.of(own, foreign).forEach(this::create);
        List<EventUri> uris = List.of(
                EventUri.of(own.getKind(), pubkeyHex, "id"),
                EventUri.of(foreign.getKind(), other.getPublicKey().value.toHex(), "id"));

        sut.deleteAllByEventUris(signer.getPublicKey(), uris, Instant.ofEpochSecond(CREATED_AT - 1)).block();
        assertThat(findAll(), containsInAnyOrder(own, foreign));

        sut.deleteAllByEventUris(signer.getPublicKey(), uris, Instant.ofEpochSecond(CREATED_AT)).block();
        assertThat(findAll(), contains(foreign));
    }
}
