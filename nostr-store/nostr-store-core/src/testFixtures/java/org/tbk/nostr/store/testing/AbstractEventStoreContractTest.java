package org.tbk.nostr.store.testing;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.store.CountResult;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.IngestResult;
import org.tbk.nostr.store.IngestResult.Status;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.StoreListener;
import org.tbk.nostr.store.StoredEvent;
import org.tbk.nostr.store.UnsupportedFilterException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.tbk.nostr.store.testing.TestEvents.event;
import static org.tbk.nostr.store.testing.TestEvents.filter;
import static org.tbk.nostr.store.testing.TestEvents.hex;
import static org.tbk.nostr.store.testing.TestEvents.idHex;
import static org.tbk.nostr.store.testing.TestEvents.ids;
import static org.tbk.nostr.store.testing.TestEvents.kinds;
import static org.tbk.nostr.store.testing.TestEvents.pubkey;
import static org.tbk.nostr.store.testing.TestEvents.tag;
import static org.tbk.nostr.store.testing.TestEvents.tagFilter;

/**
 * What every engine must do: the ingest rules, deletion, expiration, vanish requests, seen-on relays and maintenance.
 */
public abstract class AbstractEventStoreContractTest {
    private static final long NOW = 1_700_000_000L;
    private static final long HOUR_MS = 3_600_000;

    protected final AtomicLong clock = new AtomicLong(NOW);

    private EventStore store;

    protected abstract StoreTestSupport support();

    protected StoreConfig.Builder config() {
        return StoreConfig.builder().clock(clock::get);
    }

    protected EventStore open(StoreConfig config) {
        store = support().open(config);
        return store;
    }

    protected EventStore open() {
        return open(config().build());
    }

    @AfterEach
    void closeStore() {
        if (store != null) {
            store.close();
        }
    }

    private List<String> queryIds(EventStore store, Filter.Builder filter) {
        return store.query(filter.build()).stream().map(it -> hex(it.id())).toList();
    }

    private long tagRows() {
        return support().countRows("nostr_store_event_tag");
    }

    private long eventRows() {
        return support().countRows("nostr_store_event");
    }

    // --- storing

    @Test
    void itShouldStoreEventsLosslessly() {
        EventStore store = open();
        // CHECKSTYLE IGNORE AvoidEscapedUnicodeCharacters FOR NEXT 2 LINES
        Event event = event(pubkey(), 1, NOW - 10, "he\"llo\n\u0000 wörld 😀 lone \ud83d end \\ /",
                tag("e", "a".repeat(64)), tag("t", "x\ud800y", "second"), tag("-"), tag("alt", "more"), tag("e"));

        IngestResult result = store.ingest(event);
        assertThat(result.status()).isEqualTo(Status.STORED);
        assertThat(result.seq()).isGreaterThanOrEqualTo(0);

        StoredEvent stored = store.findById(event.getId().toByteArray()).orElseThrow();
        assertThat(stored.toEvent()).isEqualTo(event);
        assertThat(org.tbk.nostr.proto.json.JsonReader.fromJson(stored.toJson(), Event.newBuilder())).isEqualTo(event);
        assertThat(org.tbk.nostr.util.MoreEvents.calculateEventId(stored.toEvent())).isEqualTo(event.getId().toByteArray());

        // "e" with a value and "t": other tags are not indexed
        assertThat(tagRows()).isEqualTo(2);
    }

    @Test
    void itShouldReportDuplicates() {
        EventStore store = open();
        Event event = event(pubkey(), 1, NOW, "x");
        assertThat(store.ingest(event).status()).isEqualTo(Status.STORED);
        assertThat(store.ingest(event).status()).isEqualTo(Status.DUPLICATE);
        assertThat(eventRows()).isEqualTo(1);
    }

    @Test
    void itShouldNotStoreEphemeralOrInvalidEvents() {
        EventStore store = open();
        assertThat(store.ingest(event(pubkey(), 20_001, NOW, "x")).status()).isEqualTo(Status.EPHEMERAL);

        Event event = event(pubkey(), 1, NOW, "x");
        Event wrongId = event.toBuilder().setContent("y").build();
        IngestResult invalid = store.ingest(wrongId);
        assertThat(invalid.status()).isEqualTo(Status.INVALID);
        assertThat(invalid.message()).isNotBlank();

        assertThat(eventRows()).isZero();
    }

    @Test
    void itShouldStoreBatchesIndependently() {
        EventStore store = open();
        Event a = event(pubkey(), 1, NOW, "a");
        Event invalid = event(pubkey(), 1, NOW, "b").toBuilder().setContent("c").build();
        Event c = event(pubkey(), 1, NOW, "c");

        List<IngestResult> results = store.ingestAll(List.of(a, invalid, a, c));
        assertThat(results).extracting(IngestResult::status)
                .containsExactly(Status.STORED, Status.INVALID, Status.DUPLICATE, Status.STORED);
        assertThat(eventRows()).isEqualTo(2);
    }

    @Test
    void itShouldLeaveNothingOfEventsThatCouldNotBeStored() {
        EventStore store = open();
        support().refuseTagsOfKind(7);
        List<String> seen = new ArrayList<>();
        store.addListener((event, local) -> seen.add(hex(event.id())));
        byte[] author = pubkey();
        Event first = event(author, 1, NOW, "first", tag("t", "x"));
        Event failing = event(author, 7, NOW, "failing", tag("t", "x"));
        Event last = event(author, 1, NOW, "last", tag("t", "x"));
        Event invalid = event(author, 1, NOW, "a").toBuilder().setContent("b").build();

        // in a batch, alone, and next to an event that is refused before the transaction
        assertThat(store.ingestAll(List.of(first, failing, last))).extracting(IngestResult::status)
                .containsExactly(Status.STORED, Status.FAILED, Status.STORED);
        IngestResult alone = store.ingest(failing);
        assertThat(alone.status()).isEqualTo(Status.FAILED);
        assertThat(alone.message()).isNotBlank();
        assertThat(store.ingestAll(List.of(failing, invalid))).extracting(IngestResult::status)
                .containsExactly(Status.FAILED, Status.INVALID);

        assertThat(eventRows()).isEqualTo(2);
        assertThat(tagRows()).isEqualTo(2);
        assertThat(seen).containsExactly(idHex(first), idHex(last));
    }

    @Test
    void itShouldPassEphemeralEventsOnWithoutStoringThem() {
        EventStore store = open();
        List<String> seen = new ArrayList<>();
        store.addListener((event, local) -> seen.add(hex(event.id()) + ":" + event.seq() + ":" + local));

        Event ephemeral = event(pubkey(), 20_001, NOW, "x");
        assertThat(store.ingest(ephemeral).status()).isEqualTo(Status.EPHEMERAL);

        assertThat(seen).containsExactly(idHex(ephemeral) + ":-1:true");
        assertThat(eventRows()).isZero();
    }

    @Test
    void itShouldNotifyTheOtherListenersIfOneFails() {
        EventStore store = open();
        List<String> seen = new ArrayList<>();
        store.addListener((event, local) -> {
            throw new IllegalStateException("failing listener");
        });
        store.addListener((event, local) -> seen.add(hex(event.id())));

        Event event = event(pubkey(), 1, NOW, "x");
        assertThat(store.ingest(event).status()).isEqualTo(Status.STORED);

        assertThat(seen).containsExactly(idHex(event));
    }

    @Test
    void itShouldNotifyListenersOfStoredEventsOnly() {
        EventStore store = open();
        List<String> seen = new ArrayList<>();
        store.addListener((event, local) -> seen.add(hex(event.id()) + ":" + local));

        Event event = event(pubkey(), 1, NOW, "x");
        store.ingest(event);
        store.ingest(event);

        assertThat(seen).containsExactly(idHex(event) + ":true");
    }

    @Test
    void itShouldNotNotifyRemovedListeners() {
        EventStore store = open();
        List<String> removed = new ArrayList<>();
        List<String> kept = new ArrayList<>();
        StoreListener listener = (event, local) -> removed.add(hex(event.id()));
        store.addListener(listener);
        store.addListener((event, local) -> kept.add(hex(event.id())));

        Event first = event(pubkey(), 1, NOW, "first");
        store.ingest(first);
        store.removeListener(listener);
        Event second = event(pubkey(), 1, NOW, "second");
        store.ingest(second);

        assertThat(removed).containsExactly(idHex(first));
        assertThat(kept).containsExactly(idHex(first), idHex(second));
    }

    // --- replaceable and addressable events

    @Test
    void itShouldKeepOnlyTheLatestVersionOfReplaceableEvents() {
        EventStore store = open();
        byte[] author = pubkey();
        Event v1 = event(author, 10_002, NOW - 20, "v1", tag("r", "wss://one.example"));
        Event v2 = event(author, 10_002, NOW - 10, "v2", tag("r", "wss://two.example"));
        Event old = event(author, 10_002, NOW - 30, "v0", tag("r", "wss://zero.example"));

        assertThat(store.ingest(v1).status()).isEqualTo(Status.STORED);
        assertThat(store.ingest(v2).status()).isEqualTo(Status.STORED);
        assertThat(store.ingest(old).status()).isEqualTo(Status.OUTDATED);
        assertThat(store.ingest(v1).status()).isEqualTo(Status.OUTDATED);
        assertThat(store.ingest(v2).status()).isEqualTo(Status.DUPLICATE);

        assertThat(queryIds(store, filter().setAuthors(ids(author)))).containsExactly(idHex(v2));
        assertThat(queryIds(store, filter().addTags(tagFilter("r", "wss://one.example")))).isEmpty();
        assertThat(queryIds(store, filter().addTags(tagFilter("r", "wss://two.example")))).containsExactly(idHex(v2));
        assertThat(eventRows()).isEqualTo(1);
        assertThat(tagRows()).isEqualTo(1);

        // other kinds and other authors have their own address
        assertThat(store.ingest(event(author, 10_003, NOW - 40, "other kind")).status()).isEqualTo(Status.STORED);
        assertThat(store.ingest(event(pubkey(), 10_002, NOW - 40, "other author")).status()).isEqualTo(Status.STORED);
        assertThat(eventRows()).isEqualTo(3);
    }

    @Test
    void itShouldRetainTheLowestIdOnEqualTimestamps() {
        byte[] author = pubkey();
        Event a = event(author, 0, NOW, "a");
        Event b = event(author, 0, NOW, "b");
        Event lower = Arrays.compareUnsigned(a.getId().toByteArray(), b.getId().toByteArray()) < 0 ? a : b;
        Event higher = lower == a ? b : a;

        EventStore store = open();
        assertThat(store.ingest(lower).status()).isEqualTo(Status.STORED);
        assertThat(store.ingest(higher).status()).isEqualTo(Status.OUTDATED_LOWER_ID);
        assertThat(queryIds(store, filter().setAuthors(ids(author)))).containsExactly(idHex(lower));
        store.close();

        store = open();
        assertThat(store.ingest(higher).status()).isEqualTo(Status.STORED);
        assertThat(store.ingest(lower).status()).isEqualTo(Status.STORED);
        assertThat(queryIds(store, filter().setAuthors(ids(author)))).containsExactly(idHex(lower));
    }

    @Test
    void itShouldKeepOneVersionPerAddress() {
        EventStore store = open();
        byte[] author = pubkey();
        Event a1 = event(author, 30_023, NOW - 20, "a1", tag("d", "a"));
        Event a2 = event(author, 30_023, NOW - 10, "a2", tag("d", "a"), tag("t", "x"));
        Event b1 = event(author, 30_023, NOW - 20, "b1", tag("d", "b"));
        Event empty = event(author, 30_023, NOW - 20, "empty", tag("d", ""));
        Event absent = event(author, 30_023, NOW - 10, "absent");
        Event noValue = event(author, 30_023, NOW - 5, "no value", tag("d"), tag("d", "ignored"));

        for (Event event : List.of(a1, a2, b1, empty)) {
            assertThat(store.ingest(event).status()).isEqualTo(Status.STORED);
        }
        // a missing "d" tag and one without value are the empty identifier
        assertThat(store.ingest(absent).status()).isEqualTo(Status.STORED);
        assertThat(store.ingest(noValue).status()).isEqualTo(Status.STORED);
        assertThat(store.ingest(a1).status()).isEqualTo(Status.OUTDATED);

        assertThat(queryIds(store, filter().setAuthors(ids(author))))
                .containsExactlyInAnyOrder(idHex(a2), idHex(b1), idHex(noValue));
        assertThat(queryIds(store, filter().addTags(tagFilter("d", "a")))).containsExactly(idHex(a2));
    }

    @Test
    void itShouldReplaceAnExpiredVersionByAnOlderOne() {
        EventStore store = open();
        byte[] author = pubkey();
        Event expiring = event(author, 0, NOW - 10, "expiring", tag("expiration", Long.toString(NOW + 5)));
        Event older = event(author, 0, NOW - 20, "older");

        assertThat(store.ingest(expiring).status()).isEqualTo(Status.STORED);
        assertThat(store.ingest(older).status()).isEqualTo(Status.OUTDATED);
        clock.set(NOW + 10);
        assertThat(store.findByAddress(author, 0, "")).isEmpty();
        assertThat(store.ingest(older).status()).isEqualTo(Status.STORED);
        assertThat(queryIds(store, filter().setAuthors(ids(author)))).containsExactly(idHex(older));
    }

    // --- NIP-09

    @Test
    void itShouldDeleteEventsOfTheAuthorAndRefuseThemLater() {
        EventStore store = open();
        byte[] author = pubkey();
        Event own = event(author, 1, NOW - 10, "own", tag("t", "x"));
        Event foreign = event(pubkey(), 1, NOW - 10, "foreign");
        Event late = event(author, 1, NOW - 10, "late");
        store.ingestAll(List.of(own, foreign));

        Event deletion = event(author, 5, NOW, "", tag("e", idHex(own)), tag("e", idHex(foreign)), tag("e", idHex(late)),
                tag("e", "not an id"));
        assertThat(store.ingest(deletion).status()).isEqualTo(Status.STORED);

        assertThat(store.findById(own.getId().toByteArray())).isEmpty();
        assertThat(store.findById(foreign.getId().toByteArray())).isPresent();
        assertThat(queryIds(store, filter().addTags(tagFilter("t", "x")))).isEmpty();
        // the deletion request stays
        assertThat(queryIds(store, filter().setKinds(kinds(5)))).containsExactly(idHex(deletion));

        assertThat(store.ingest(own).status()).isEqualTo(Status.DELETED);
        assertThat(store.ingest(late).status()).isEqualTo(Status.DELETED);
        assertThat(store.isDeleted(late)).isTrue();
        assertThat(store.isDeleted(foreign)).isFalse();
    }

    @Test
    void itShouldNotDeleteDeletionRequests() {
        EventStore store = open();
        byte[] author = pubkey();
        Event note = event(author, 1, NOW - 10, "note");
        Event deletion = event(author, 5, NOW - 5, "", tag("e", idHex(note)));
        Event deletionOfDeletion = event(author, 5, NOW, "", tag("e", idHex(deletion)));
        store.ingestAll(List.of(note, deletion, deletionOfDeletion));

        assertThat(store.findById(deletion.getId().toByteArray())).isPresent();
        assertThat(store.ingest(deletion).status()).isEqualTo(Status.DUPLICATE);
        assertThat(store.ingest(note).status()).isEqualTo(Status.DELETED);
    }

    @Test
    void itShouldDeleteAddressesUpToTheRequest() {
        EventStore store = open();
        byte[] author = pubkey();
        String address = "30023:" + hex(author) + ":a";
        Event v1 = event(author, 30_023, NOW - 20, "v1", tag("d", "a"));
        Event other = event(author, 30_023, NOW - 20, "other", tag("d", "b"));
        Event sameSecond = event(author, 30_023, NOW - 10, "of the second of the request", tag("d", "c"));
        Event profile = event(author, 0, NOW - 20, "profile");
        store.ingestAll(List.of(v1, other, sameSecond, profile));

        Event deletion = event(author, 5, NOW - 10, "", tag("a", address), tag("a", "0:" + hex(author)),
                tag("a", "30023:" + hex(author) + ":c"),
                tag("a", "30023:" + hex(pubkey()) + ":a"), tag("a", "nonsense"), tag("a", "1:" + hex(author) + ":"));
        assertThat(store.ingest(deletion).status()).isEqualTo(Status.STORED);

        assertThat(queryIds(store, filter().setAuthors(ids(author)).setKinds(kinds(0, 30_023)))).containsExactly(idHex(other));

        // versions up to the request are refused, newer ones accepted
        assertThat(store.ingest(v1).status()).isEqualTo(Status.DELETED);
        assertThat(store.ingest(event(author, 30_023, NOW - 10, "same second", tag("d", "a"))).status()).isEqualTo(Status.DELETED);
        assertThat(store.ingest(profile).status()).isEqualTo(Status.DELETED);
        Event v2 = event(author, 30_023, NOW - 5, "v2", tag("d", "a"));
        assertThat(store.ingest(v2).status()).isEqualTo(Status.STORED);
        assertThat(store.ingest(event(author, 0, NOW - 5, "new profile")).status()).isEqualTo(Status.STORED);
    }

    @Test
    void itShouldForgetADeletedVersionWithItsDeletionRequest() {
        EventStore store = open();
        byte[] author = pubkey();
        Event a = event(author, 30_023, NOW - 10, "a", tag("d", "a"));
        Event b = event(author, 30_023, NOW - 10, "b", tag("d", "b"));
        Event deletionOfA = event(author, 5, NOW - 5, "", tag("e", idHex(a)));
        Event deletionOfB = event(author, 5, NOW - 5, "", tag("e", idHex(b)));
        store.ingestAll(List.of(a, b, deletionOfA, deletionOfB));

        assertThat(store.deleteByIds(List.of(deletionOfA.getId().toByteArray()))).isEqualTo(1);

        // what is left belongs to the other request: its tag, and the version it deleted
        assertThat(tagRows()).isEqualTo(2);
        assertThat(store.ingest(a).status()).isEqualTo(Status.STORED);
        assertThat(store.ingest(b).status()).isEqualTo(Status.DELETED);
    }

    @Test
    void itShouldNotDeleteVersionsNewerThanTheRequest() {
        EventStore store = open();
        byte[] author = pubkey();
        Event current = event(author, 30_023, NOW, "current", tag("d", "a"));
        store.ingest(current);
        store.ingest(event(author, 5, NOW - 10, "", tag("a", "30023:" + hex(author) + ":a")));

        assertThat(store.findById(current.getId().toByteArray())).isPresent();
    }

    @Test
    void itShouldRefuseOlderVersionsOfAVersionDeletedById() {
        EventStore store = open();
        byte[] author = pubkey();
        Event v1 = event(author, 30_023, NOW - 30, "v1", tag("d", "a"));
        Event v2 = event(author, 30_023, NOW - 20, "v2", tag("d", "a"));
        Event otherAddress = event(author, 30_023, NOW - 30, "other", tag("d", "b"));
        Event profile1 = event(author, 0, NOW - 30, "profile 1");
        Event profile2 = event(author, 0, NOW - 20, "profile 2");
        store.ingestAll(List.of(v1, v2, profile1, profile2));

        Event deletion = event(author, 5, NOW - 25, "", tag("e", idHex(v2)), tag("e", idHex(profile2)));
        assertThat(store.ingest(deletion).status()).isEqualTo(Status.STORED);

        // the replaced versions must not come back
        assertThat(store.ingest(v2).status()).isEqualTo(Status.DELETED);
        assertThat(store.ingest(v1).status()).isEqualTo(Status.DELETED);
        assertThat(store.ingest(profile1).status()).isEqualTo(Status.DELETED);
        assertThat(store.ingest(otherAddress).status()).isEqualTo(Status.STORED);
        // tag filters do not see the entry that remembers the deleted version
        assertThat(queryIds(store, filter().addTags(tagFilter("a", "30023:" + hex(author) + ":a")))).isEmpty();
        assertThat(store.count(List.of(filter().setKinds(kinds(5)).build())).count()).isEqualTo(1);

        // newer versions are accepted
        assertThat(store.ingest(v1).status()).isEqualTo(Status.DELETED);
        Event v3 = event(author, 30_023, NOW - 19, "v3", tag("d", "a"));
        assertThat(store.ingest(v3).status()).isEqualTo(Status.STORED);
        assertThat(store.findByAddress(author, 30_023, "a").map(it -> hex(it.id()))).contains(idHex(v3));
        assertThat(store.findByAddress(author, 30_023, "missing")).isEmpty();
        assertThat(store.findByAddress(author, 0, "ignored")).isEmpty();
    }

    @Test
    void itShouldLetDeletionRequestsExpireUnlessToldOtherwise() {
        for (boolean expire : new boolean[]{true, false}) {
            clock.set(NOW);
            EventStore store = open(config().deletionRequestsExpire(expire).build());
            byte[] author = pubkey();
            Event note = event(author, 1, NOW - 10, "note");
            Event deletion = event(author, 5, NOW, "", tag("e", idHex(note)), tag("expiration", Long.toString(NOW + 5)));
            store.ingestAll(List.of(note, deletion));
            assertThat(store.ingest(note).status()).isEqualTo(Status.DELETED);

            clock.set(NOW + 10);
            assertThat(queryIds(store, filter().setKinds(kinds(5)))).isEmpty();
            assertThat(store.purgeExpired(NOW, 100)).isZero();
            assertThat(store.purgeExpired(100)).isEqualTo(expire ? 1 : 0);
            assertThat(store.ingest(note).status()).isEqualTo(expire ? Status.STORED : Status.DELETED);
            store.close();
        }
    }

    @Test
    void itShouldKeepTheLowestIdsAtTheLimitIfToldSo() {
        EventStore store = open(config().strictTieOrder(true).build());
        byte[] author = pubkey();
        List<Event> events = new ArrayList<>();
        for (int i = 0; i < 12; i++) {
            events.add(event(author, 1, NOW - i / 6, "note " + i, tag("t", "tie"), tag("t", "other")));
        }
        store.ingestAll(events);
        List<String> expected = events.stream()
                .sorted(Comparator.comparingLong(Event::getCreatedAt).reversed().thenComparing(it -> idHex(it)))
                .map(it -> idHex(it))
                .toList();

        for (int limit = 1; limit <= 12; limit++) {
            assertThat(queryIds(store, filter().setAuthors(ids(author)).setLimit(limit))).isEqualTo(expected.subList(0, limit));
            assertThat(queryIds(store, filter().addTags(tagFilter("t", "tie", "other")).setLimit(limit))).isEqualTo(expected.subList(0, limit));
            assertThat(queryIds(store, filter().setLimit(limit).setSince(NOW - 1))).isEqualTo(expected.subList(0, limit));
        }
    }

    @Test
    void itShouldLetRecipientsDeleteGiftWraps() {
        EventStore store = open();
        byte[] recipient = pubkey();
        Event wrap = event(pubkey(), 1059, NOW - 10, "wrapped", tag("p", hex(recipient)));
        Event otherWrap = event(pubkey(), 1059, NOW - 10, "wrapped", tag("p", hex(pubkey())));
        store.ingestAll(List.of(wrap, otherWrap));

        store.ingest(event(recipient, 5, NOW, "", tag("e", idHex(wrap)), tag("e", idHex(otherWrap))));

        assertThat(store.findById(wrap.getId().toByteArray())).isEmpty();
        assertThat(store.findById(otherWrap.getId().toByteArray())).isPresent();
        assertThat(store.ingest(wrap).status()).isEqualTo(Status.DELETED);
    }

    // --- NIP-40

    @Test
    void itShouldHideAndPurgeExpiredEvents() {
        EventStore store = open();
        byte[] author = pubkey();
        Event expiring = event(author, 1, NOW - 10, "expiring", tag("expiration", Long.toString(NOW + 5)), tag("t", "x"));
        Event invalid = event(author, 1, NOW - 10, "invalid", tag("expiration", "soon"), tag("expiration", "-1"), tag("t", "x"));
        Event later = event(author, 1, NOW - 10, "second valid", tag("expiration", "x"), tag("expiration", Long.toString(NOW + 500)));
        Event expired = event(author, 1, NOW - 10, "expired", tag("expiration", Long.toString(NOW)));

        assertThat(store.ingest(expired).status()).isEqualTo(Status.EXPIRED);
        store.ingestAll(List.of(expiring, invalid, later));
        assertThat(queryIds(store, filter().setAuthors(ids(author)))).hasSize(3);

        clock.set(NOW + 5);
        assertThat(queryIds(store, filter().setAuthors(ids(author)))).containsExactlyInAnyOrder(idHex(invalid), idHex(later));
        assertThat(queryIds(store, filter().addTags(tagFilter("t", "x")))).containsExactly(idHex(invalid));
        assertThat(queryIds(store, filter().setIds(ids(expiring.getId().toByteArray())))).isEmpty();
        assertThat(store.findById(expiring.getId().toByteArray())).isEmpty();
        assertThat(eventRows()).isEqualTo(3);

        assertThat(store.purgeExpired(100)).isEqualTo(1);
        assertThat(store.purgeExpired(100)).isZero();
        assertThat(eventRows()).isEqualTo(2);
        assertThat(tagRows()).isEqualTo(1);
    }

    // expired events stay until they are purged: they must not use up the limit
    @Test
    void itShouldSkipExpiredEventsBeforeTheLimit() {
        EventStore store = open();
        byte[] author = pubkey();
        List<Event> lasting = new ArrayList<>();
        List<Event> expiring = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            lasting.add(event(author, 1, NOW - 100 - i, "lasting " + i, tag("t", "x"), tag("g", "y")));
            expiring.add(event(author, 1, NOW - 10 - i, "expiring " + i, tag("expiration", Long.toString(NOW + 5)), tag("t", "x"), tag("g", "y")));
        }
        store.ingestAll(lasting);
        store.ingestAll(expiring);

        List<Supplier<Filter.Builder>> filters = List.of(
                () -> filter().setAuthors(ids(author)),
                () -> filter().setAuthors(ids(author)).setKinds(kinds(1)),
                () -> filter().setKinds(kinds(1)),
                () -> filter().setSince(NOW - 1_000),
                () -> filter().addTags(tagFilter("t", "x")),
                () -> filter().addTags(tagFilter("t", "x")).addTags(tagFilter("g", "y")),
                () -> filter().addTags(tagFilter("t", "x")).setAuthors(ids(author)));

        for (Supplier<Filter.Builder> filter : filters) {
            assertThat(queryIds(store, filter.get().setLimit(2))).containsExactly(idHex(expiring.get(0)), idHex(expiring.get(1)));
            assertThat(store.count(List.of(filter.get().build())).count()).isEqualTo(6);
        }

        clock.set(NOW + 5);
        for (Supplier<Filter.Builder> filter : filters) {
            assertThat(queryIds(store, filter.get().setLimit(2))).containsExactly(idHex(lasting.get(0)), idHex(lasting.get(1)));
            assertThat(store.count(List.of(filter.get().build())).count()).isEqualTo(3);
        }
    }

    // --- NIP-62

    @Test
    void itShouldApplyRequestsToVanish() {
        EventStore store = open(config().deleteChunkSize(7).vanishCheckIntervalMs(HOUR_MS).build());
        assertThat(store.appliesVanish()).isTrue();
        byte[] author = pubkey();
        List<Event> events = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            events.add(event(author, 1, NOW - 100 + i, "note " + i, tag("t", "x")));
        }
        Event profile = event(author, 0, NOW - 50, "profile");
        Event deletion = event(author, 5, NOW - 40, "", tag("e", "a".repeat(64)));
        Event wrap = event(pubkey(), 1059, NOW - 50, "wrapped", tag("p", hex(author)));
        Event laterWrap = event(pubkey(), 1059, NOW - 5, "wrapped later", tag("p", hex(author)));
        Event foreign = event(pubkey(), 1, NOW - 50, "foreign", tag("p", hex(author)));
        Event newer = event(author, 1, NOW, "newer");
        events.addAll(List.of(profile, deletion, wrap, laterWrap, foreign, newer));
        store.ingestAll(events);

        Event vanish = event(author, 62, NOW - 10, "bye", tag("relay", "ALL_RELAYS"));
        assertThat(store.ingest(vanish).status()).isEqualTo(Status.STORED);
        assertThat(store.ingest(vanish).status()).isEqualTo(Status.DUPLICATE);

        // at least the first chunk has been deleted with the request, the others follow in the background
        assertThat(store.query(filter().setLimit(100).build())).hasSizeLessThanOrEqualTo(events.size() - 7);
        awaitVanished();
        assertThat(queryIds(store, filter().setLimit(100)))
                .containsExactlyInAnyOrder(idHex(foreign), idHex(newer), idHex(laterWrap));
        assertThat(support().countRows("nostr_store_vanish")).isEqualTo(1);
        assertThat(queryIds(store, filter().setKinds(kinds(62)))).isEmpty();
        assertThat(tagRows()).isEqualTo(2);

        assertThat(store.ingest(events.getFirst()).status()).isEqualTo(Status.VANISHED);
        assertThat(store.ingest(event(author, 1, NOW - 10, "same second")).status()).isEqualTo(Status.VANISHED);
        assertThat(store.ingest(event(author, 1, NOW - 9, "after")).status()).isEqualTo(Status.STORED);

        // gift wraps to the author are refused up to the time of the request only
        assertThat(store.ingest(wrap).status()).isEqualTo(Status.VANISHED);
        assertThat(store.ingest(event(pubkey(), 1059, NOW - 10, "same second", tag("p", hex(author)))).status()).isEqualTo(Status.VANISHED);
        assertThat(store.ingest(event(pubkey(), 1059, NOW - 9, "after", tag("p", hex(author)))).status()).isEqualTo(Status.STORED);

        // an older request changes nothing, a newer one extends the range
        assertThat(store.ingest(event(author, 62, NOW - 20, "older")).status()).isEqualTo(Status.DUPLICATE);
        assertThat(store.ingest(event(author, 62, NOW, "newer")).status()).isEqualTo(Status.STORED);
        awaitVanished();
        assertThat(queryIds(store, filter().setLimit(100))).containsExactly(idHex(foreign));
        assertThat(support().countRows("nostr_store_vanish")).isEqualTo(1);
    }

    // many times: a delete that is merely quick in the background would not always be done in time
    @Test
    void itShouldHaveDeletedSmallAuthorsWhenARequestToVanishReturns() {
        EventStore store = open(config().vanishCheckIntervalMs(HOUR_MS).build());
        for (int round = 0; round < 50; round++) {
            byte[] author = pubkey();
            List<Event> events = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                events.add(event(author, 1, NOW - 100 + i, "note " + i, tag("t", "x")));
            }
            // a version deleted by id is remembered: that goes as well
            Event article = event(author, 30_023, NOW - 100, "article", tag("d", "a"));
            events.add(article);
            events.add(event(author, 5, NOW - 50, "", tag("e", idHex(article))));
            store.ingestAll(events);

            assertThat(store.ingest(event(author, 62, NOW, "bye")).status()).isEqualTo(Status.STORED);

            assertThat(eventRows()).isZero();
            assertThat(tagRows()).isZero();
            assertThat(support().countRows("nostr_store_vanish WHERE pending = 1")).isZero();
        }
    }

    @Test
    void itShouldApplyANewerRequestToVanishWhileAnOlderOneIsUnfinished() {
        EventStore store = open(config().deleteChunkSize(3).vanishCheckIntervalMs(HOUR_MS).build());
        byte[] author = leaveVanishUnfinished(store);
        Event between = event(author, 1, NOW + 5, "between the requests");
        Event after = event(author, 1, NOW + 20, "after the requests");
        assertThat(store.ingestAll(List.of(between, after))).allMatch(it -> it.status() == Status.STORED);

        assertThat(store.ingest(event(author, 62, NOW - 10, "older")).status()).isEqualTo(Status.DUPLICATE);
        assertThat(store.ingest(event(author, 62, NOW + 10, "newer")).status()).isEqualTo(Status.STORED);

        awaitVanished();
        assertThat(queryIds(store, filter().setAuthors(ids(author)))).containsExactly(idHex(after));
        assertThat(store.ingest(between).status()).isEqualTo(Status.VANISHED);
        assertThat(support().countRows("nostr_store_vanish")).isEqualTo(1);
    }

    @Test
    void itShouldFinishARequestToVanishInterruptedByClosing() {
        EventStore first = open(config().deleteChunkSize(1).vanishCheckIntervalMs(HOUR_MS).build());
        byte[] author = pubkey();
        List<Event> events = new ArrayList<>();
        for (int i = 0; i < 1_000; i++) {
            events.add(event(author, 1, NOW - 2_000 + i, "note " + i));
        }
        first.ingestAll(events);
        assertThat(first.ingest(event(author, 62, NOW, "bye")).status()).isEqualTo(Status.STORED);

        long start = System.nanoTime();
        first.close();
        assertThat(System.nanoTime() - start).as("closing does not wait for the delete").isLessThan(5_000_000_000L);

        EventStore store = support().reopen(config().vanishCheckIntervalMs(HOUR_MS).build());
        try {
            awaitVanished();
            assertThat(eventRows()).isZero();
        } finally {
            store.close();
        }
    }

    @Test
    void itShouldRefuseRequestsToVanishFromTheFuture() {
        EventStore store = open();
        byte[] author = pubkey();
        Event note = event(author, 1, NOW, "note");
        store.ingest(note);

        IngestResult refused = store.ingest(event(author, 62, NOW + 601, "bye"));
        assertThat(refused.status()).isEqualTo(Status.INVALID);
        assertThat(refused.message()).isEqualTo("created_at is in the future.");
        assertThat(support().countRows("nostr_store_vanish")).isZero();
        assertThat(queryIds(store, filter().setLimit(100))).containsExactly(idHex(note));

        // clocks may be a little off
        assertThat(store.ingest(event(author, 62, NOW + 600, "bye")).status()).isEqualTo(Status.STORED);
        assertThat(eventRows()).isZero();
    }

    // what a crash leaves behind: the request is recorded, but events are left
    @Test
    void itShouldFinishRequestsToVanishWhenOpened() {
        EventStore first = open(config().vanishCheckIntervalMs(HOUR_MS).build());
        byte[] author = leaveVanishUnfinished(first);
        first.close();
        assertThat(eventRows()).isEqualTo(11);

        EventStore store = support().reopen(config().deleteChunkSize(3).vanishCheckIntervalMs(HOUR_MS).build());
        try {
            awaitVanished();
            assertThat(queryIds(store, filter().setAuthors(ids(author)))).isEmpty();
            assertThat(eventRows()).isEqualTo(1);
        } finally {
            store.close();
        }
    }

    // what another process leaves behind
    @Test
    void itShouldLookForUnfinishedRequestsToVanishRegularly() {
        EventStore store = open(config().deleteChunkSize(3).vanishCheckIntervalMs(100).build());
        byte[] author = leaveVanishUnfinished(store);

        awaitVanished();
        assertThat(queryIds(store, filter().setAuthors(ids(author)))).isEmpty();
        assertThat(eventRows()).isEqualTo(1);
    }

    /**
     * Leaves ten events of a vanished author and one of another author.
     */
    private byte[] leaveVanishUnfinished(EventStore store) {
        byte[] author = pubkey();
        assertThat(store.ingest(event(author, 62, NOW - 50, "bye")).status()).isEqualTo(Status.STORED);
        List<Event> events = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            events.add(event(author, 1, NOW - 40 + i, "note " + i, tag("t", "x")));
        }
        events.add(event(pubkey(), 1, NOW - 40, "foreign"));
        assertThat(store.ingestAll(events)).allMatch(it -> it.status() == Status.STORED);
        support().execute("UPDATE nostr_store_vanish SET until = " + NOW + ", pending = 1");
        return author;
    }

    private void awaitVanished() {
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (support().countRows("nostr_store_vanish WHERE pending = 1") > 0) {
            assertThat(System.nanoTime()).as("requests to vanish are still pending").isLessThan(deadline);
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    @Test
    void itShouldStoreVanishRequestsAsEventsIfDisabled() {
        EventStore store = open(config().applyVanishRequests(false).build());
        assertThat(store.appliesVanish()).isFalse();
        byte[] author = pubkey();
        Event note = event(author, 1, NOW - 100, "note");
        Event vanish = event(author, 62, NOW - 10, "bye", tag("relay", "ALL_RELAYS"));
        store.ingestAll(List.of(note, vanish));

        assertThat(queryIds(store, filter().setAuthors(ids(author)))).containsExactly(idHex(vanish), idHex(note));
        assertThat(support().countRows("nostr_store_vanish")).isZero();
    }

    @Test
    void itShouldKnowVanishedAuthors() {
        EventStore store = open();
        byte[] author = pubkey();
        store.ingest(event(author, 1, NOW - 100, "note"));
        assertThat(store.isVanished(author)).isFalse();

        assertThat(store.ingest(event(author, 62, NOW - 10, "bye")).status()).isEqualTo(Status.STORED);

        assertThat(store.isVanished(author)).isTrue();
        assertThat(store.isVanished(pubkey())).isFalse();
    }

    @Test
    void itShouldNotKnowVanishedAuthorsIfDisabled() {
        byte[] author = pubkey();
        EventStore enabled = open();
        enabled.ingest(event(author, 62, NOW - 10, "bye"));
        assertThat(enabled.isVanished(author)).isTrue();
        enabled.close();

        EventStore disabled = open(config().applyVanishRequests(false).build());

        assertThat(disabled.isVanished(author)).isFalse();
    }

    // --- seen-on relays

    @Test
    void itShouldRecordTheRelaysOfAnEvent() {
        EventStore store = open();
        Event event = event(pubkey(), 1, NOW, "x");
        Event replaceable = event(pubkey(), 0, NOW, "profile");

        assertThat(store.ingest(event, "wss://Relay.Example.com/").status()).isEqualTo(Status.STORED);
        assertThat(store.ingest(event, "wss://relay.example.com").status()).isEqualTo(Status.DUPLICATE);
        clock.set(NOW + 1);
        assertThat(store.ingest(event, "wss://other.example.com:444/path").status()).isEqualTo(Status.DUPLICATE);
        assertThat(store.ingest(replaceable, "wss://relay.example.com").status()).isEqualTo(Status.STORED);
        assertThat(store.ingest(replaceable, "ws://third.example.com:80").status()).isEqualTo(Status.DUPLICATE);
        assertThat(store.ingest(event).status()).isEqualTo(Status.DUPLICATE);

        assertThat(store.findRelays(event.getId().toByteArray()))
                .containsExactly("wss://relay.example.com", "wss://other.example.com:444/path");
        assertThat(store.findRelays(replaceable.getId().toByteArray()))
                .containsExactlyInAnyOrder("wss://relay.example.com", "ws://third.example.com");
        assertThat(support().countRows("nostr_store_relay")).isEqualTo(3);

        assertThat(store.deleteByIds(List.of(event.getId().toByteArray()))).isEqualTo(1);
        assertThat(store.findRelays(event.getId().toByteArray())).isEmpty();
        assertThat(support().countRows("nostr_store_event_relay")).isEqualTo(2);
    }

    // every way an event is deleted also deletes the relays it was seen on
    @Test
    void itShouldForgetTheRelaysOfDeletedEvents() {
        EventStore store = open(config().deleteChunkSize(2).vanishCheckIntervalMs(HOUR_MS).build());
        String relay = "wss://relay.example.com";
        byte[] author = pubkey();
        byte[] other = pubkey();

        Event byId0 = event(other, 1, NOW - 90, "by id 0");
        Event byId1 = event(other, 1, NOW - 90, "by id 1");
        Event expiring = event(other, 1, NOW - 90, "expiring", tag("expiration", Long.toString(NOW + 1)));
        Event old0 = event(other, 1, NOW - 200, "old 0");
        Event old1 = event(other, 1, NOW - 200, "old 1");
        Event old2 = event(other, 1, NOW - 200, "old 2");
        Event deleted = event(other, 1, NOW - 90, "deleted");
        Event profile = event(other, 0, NOW - 90, "profile");
        List<Event> authors = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            authors.add(event(author, 1, NOW - 80 + i, "note " + i));
        }
        Event wrap = event(pubkey(), 1059, NOW - 80, "wrapped", tag("p", hex(author)));
        Event kept = event(other, 1, NOW - 10, "kept");
        List<Event> events = new ArrayList<>(List.of(byId0, byId1, expiring, old0, old1, old2, deleted, profile, wrap, kept));
        events.addAll(authors);
        store.ingestAll(events, relay);
        assertThat(support().countRows("nostr_store_event_relay")).isEqualTo(15);

        assertThat(store.deleteByIds(List.of(byId0.getId().toByteArray(), byId1.getId().toByteArray()))).isEqualTo(2);
        assertThat(support().countRows("nostr_store_event_relay")).isEqualTo(13);

        clock.set(NOW + 2);
        assertThat(store.purgeExpired(100)).isEqualTo(1);
        assertThat(support().countRows("nostr_store_event_relay")).isEqualTo(12);

        assertThat(store.deleteCreatedBefore(NOW - 100, 100)).isEqualTo(3);
        assertThat(support().countRows("nostr_store_event_relay")).isEqualTo(9);

        store.ingest(event(other, 5, NOW - 5, "", tag("e", idHex(deleted))), relay);
        store.ingest(event(other, 0, NOW - 5, "new profile"), relay);
        // the deletion request and the new profile came, the deleted note and the old profile went
        assertThat(support().countRows("nostr_store_event_relay")).isEqualTo(9);

        store.ingest(event(author, 62, NOW - 10, "bye", tag("relay", "ALL_RELAYS")), relay);
        awaitVanished();
        // five notes and the gift wrap went; the request itself is not stored
        assertThat(support().countRows("nostr_store_event_relay")).isEqualTo(3);
        assertThat(store.findRelays(kept.getId().toByteArray())).containsExactly(relay);
    }

    // --- maintenance

    @Test
    void itShouldDeleteOldEventsButKeepDeletionRequests() {
        EventStore store = open(config().deleteChunkSize(3).build());
        byte[] author = pubkey();
        List<Event> events = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            events.add(event(author, 1, NOW - 100 + i, "note " + i, tag("t", "x")));
        }
        Event deletion = event(author, 5, NOW - 100, "", tag("e", "b".repeat(64)));
        events.add(deletion);
        store.ingestAll(events);

        assertThat(store.deleteCreatedBefore(NOW - 95, 100)).isEqualTo(5);
        assertThat(queryIds(store, filter().setAuthors(ids(author)))).hasSize(6).contains(idHex(deletion));
        assertThat(store.deleteCreatedBefore(NOW, 2)).isEqualTo(2);
        assertThat(tagRows()).isEqualTo(4);
    }

    // --- queries

    @Test
    void itShouldOrderByCreatedAtThenId() {
        EventStore store = open();
        byte[] author = pubkey();
        List<Event> events = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            events.add(event(author, 1, NOW - (i % 3), "note " + i));
        }
        store.ingestAll(events);

        List<String> expected = events.stream()
                .sorted((x, y) -> x.getCreatedAt() != y.getCreatedAt()
                        ? Long.compare(y.getCreatedAt(), x.getCreatedAt())
                        : idHex(x).compareTo(idHex(y)))
                .map(TestEvents::idHex)
                .toList();
        assertThat(queryIds(store, filter().setAuthors(ids(author)))).isEqualTo(expected);
        assertThat(queryIds(store, filter())).isEqualTo(expected);
    }

    @Test
    void itShouldApplyLimitsAndGuards() {
        EventStore store = open(config().maxLimit(5).defaultLimit(3).maxRanges(4).build());
        byte[] author = pubkey();
        for (int i = 0; i < 10; i++) {
            store.ingest(event(author, 1, NOW - i, "note " + i));
        }

        assertThat(store.query(filter().build())).hasSize(3);
        assertThat(store.query(filter().setLimit(100).build())).hasSize(5);
        assertThat(store.query(filter().setLimit(0).build())).isEmpty();
        assertThat(store.query(filter().setKinds(kinds()).build())).isEmpty();
        assertThat(store.query(filter().setAuthors(ids()).build())).isEmpty();
        assertThat(store.query(filter().setSince(NOW - 2).setUntil(NOW - 1).setLimit(5).build())).hasSize(2);
        assertThat(store.query(List.of(filter().setLimit(2).build(), filter().setUntil(NOW - 8).build()))).hasSize(4);

        assertThatThrownBy(() -> store.query(filter().setAuthors(ids(author, pubkey(), pubkey())).setKinds(kinds(1, 2)).build()))
                .isInstanceOf(UnsupportedFilterException.class);
        assertThatThrownBy(() -> store.query(filter().addTags(tagFilter("alt", "x")).build()))
                .isInstanceOf(UnsupportedFilterException.class);
        assertThatThrownBy(() -> store.query(filter().setSearch("x").build()))
                .isInstanceOf(UnsupportedFilterException.class);
    }

    @Test
    void itShouldAnswerFiltersWithoutKindsWhateverIsStored() {
        EventStore store = open(config().maxRanges(4).build());
        byte[] author = pubkey();
        String target = "d".repeat(64);
        // more kinds than ranges a filter may name
        for (int kind = 1; kind <= 6; kind++) {
            store.ingest(event(author, kind, NOW - kind, "kind " + kind, tag("e", target)));
        }

        Filter byAuthor = filter().setAuthors(ids(author)).build();
        Filter byTag = filter().addTags(tagFilter("e", target)).build();

        assertThat(store.query(byAuthor)).hasSize(6);
        assertThat(store.query(byTag)).hasSize(6);
        assertThat(store.count(List.of(byAuthor)).count()).isEqualTo(6);
        assertThat(store.count(List.of(byTag)).count()).isEqualTo(6);

        assertThatThrownBy(() -> store.query(filter().setAuthors(ids(author)).setKinds(kinds(1, 2, 3, 4, 5)).build()))
                .isInstanceOf(UnsupportedFilterException.class);
    }

    @Test
    void itShouldCount() {
        EventStore store = open();
        byte[] author = pubkey();
        String target = "d".repeat(64);
        for (int i = 0; i < 12; i++) {
            store.ingest(event(i % 2 == 0 ? author : pubkey(), i % 3 == 0 ? 7 : 1, NOW - i, "note " + i, tag("e", target)));
        }

        assertThat(store.count(List.of(filter().addTags(tagFilter("e", target)).setKinds(kinds(7)).build())))
                .isEqualTo(new CountResult(4, false));
        assertThat(store.count(List.of(filter().addTags(tagFilter("e", target)).build())).count()).isEqualTo(12);
        assertThat(store.count(List.of(filter().setAuthors(ids(author)).setLimit(1).build())).count()).isEqualTo(6);
        assertThat(store.count(List.of(filter().setAuthors(ids(author)).setLimit(0).build())).count()).isEqualTo(6);

        // an event may be counted once per filter, and once per value of a tag
        assertThat(store.count(List.of(filter().setAuthors(ids(author)).build(), filter().setKinds(kinds(7)).build())))
                .isEqualTo(new CountResult(10, true));
        assertThat(store.count(List.of(filter().addTags(tagFilter("e", target, "e".repeat(64))).build())))
                .isEqualTo(new CountResult(12, true));
        assertThat(store.count(List.of(filter().setKinds(kinds(1)).build())).count()).isEqualTo(8);
        assertThat(store.count(List.of(filter().setSince(NOW - 2).build())).count()).isEqualTo(3);
        assertThat(store.count(List.of(filter().addTags(tagFilter("e", target)).setAuthors(ids(author)).build())).count()).isEqualTo(6);
        assertThat(store.count(List.of(filter().setKinds(kinds()).build())).count()).isZero();
    }
}
