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
import org.tbk.nostr.store.StoredEvent;
import org.tbk.nostr.store.UnsupportedFilterException;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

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
 * What every engine must do: the ingest rules, deletion, expiration, vanish requests, client mode and maintenance.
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
        return support().countRows("event_tag");
    }

    private long eventRows() {
        return support().countRows("event");
    }

    // --- storing

    @Test
    void itShouldStoreEventsLosslessly() {
        EventStore store = open();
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
    void itShouldNotifyListenersOfStoredEventsOnly() {
        EventStore store = open();
        List<String> seen = new ArrayList<>();
        store.addListener((event, local) -> seen.add(hex(event.id()) + ":" + local));

        Event event = event(pubkey(), 1, NOW, "x");
        store.ingest(event);
        store.ingest(event);

        assertThat(seen).containsExactly(idHex(event) + ":true");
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
        Event profile = event(author, 0, NOW - 20, "profile");
        store.ingestAll(List.of(v1, other, profile));

        Event deletion = event(author, 5, NOW - 10, "", tag("a", address), tag("a", "0:" + hex(author)),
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

        // it survives a rebuild of the index, and newer versions are accepted
        store.rebuildTagIndex();
        assertThat(store.removeOrphanTagRows(100)).isZero();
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

    // --- NIP-62

    @Test
    void itShouldApplyRequestsToVanish() {
        EventStore store = open(config().deleteChunkSize(7).vanishCheckIntervalMs(HOUR_MS).build());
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

        // at least the first chunk has been deleted with the request, the others follow in the background
        assertThat(store.query(filter().setLimit(100).build())).hasSizeLessThanOrEqualTo(events.size() - 7);
        awaitVanished();
        assertThat(queryIds(store, filter().setLimit(100)))
                .containsExactlyInAnyOrder(idHex(foreign), idHex(newer), idHex(laterWrap));
        assertThat(support().countRows("vanish")).isEqualTo(1);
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
        assertThat(support().countRows("vanish")).isEqualTo(1);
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
            store.ingestAll(events);

            assertThat(store.ingest(event(author, 62, NOW, "bye")).status()).isEqualTo(Status.STORED);

            assertThat(eventRows()).isZero();
            assertThat(tagRows()).isZero();
            assertThat(support().countRows("vanish WHERE pending = 1")).isZero();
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
        assertThat(support().countRows("vanish")).isEqualTo(1);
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
        assertThat(support().countRows("vanish")).isZero();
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
        support().execute("UPDATE vanish SET until = " + NOW + ", pending = 1");
        return author;
    }

    private void awaitVanished() {
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (support().countRows("vanish WHERE pending = 1") > 0) {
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
        EventStore store = open(config().vanishEnabled(false).build());
        byte[] author = pubkey();
        Event note = event(author, 1, NOW - 100, "note");
        Event vanish = event(author, 62, NOW - 10, "bye", tag("relay", "ALL_RELAYS"));
        store.ingestAll(List.of(note, vanish));

        assertThat(queryIds(store, filter().setAuthors(ids(author)))).containsExactly(idHex(vanish), idHex(note));
        assertThat(support().countRows("vanish")).isZero();
    }

    // --- client mode

    @Test
    void itShouldRecordTheRelaysOfAnEvent() {
        EventStore store = open(config().clientMode(true).build());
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
        assertThat(support().countRows("relay")).isEqualTo(3);

        assertThat(store.deleteByIds(List.of(event.getId().toByteArray()))).isEqualTo(1);
        assertThat(store.findRelays(event.getId().toByteArray())).isEmpty();
        assertThat(support().countRows("event_relay")).isEqualTo(2);
    }

    @Test
    void itShouldRefuseRelaysOutsideClientMode() {
        EventStore store = open();
        assertThatThrownBy(() -> store.ingest(event(pubkey(), 1, NOW, "x"), "wss://relay.example.com"))
                .isInstanceOf(IllegalStateException.class);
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

    @Test
    void itShouldRebuildTheTagIndex() {
        EventStore store = open();
        byte[] author = pubkey();
        Event a = event(author, 1, NOW - 2, "a", tag("t", "x"), tag("e", "c".repeat(64)));
        Event b = event(author, 30_023, NOW - 1, "b", tag("d", "article"), tag("t", "x"));
        store.ingestAll(List.of(a, b));
        long tagRows = tagRows();

        assertThat(store.removeOrphanTagRows(100)).isZero();
        assertThat(store.rebuildTagIndex()).isEqualTo(2);

        assertThat(tagRows()).isEqualTo(tagRows);
        assertThat(queryIds(store, filter().addTags(tagFilter("t", "x")))).containsExactly(idHex(b), idHex(a));
        assertThat(store.ingest(event(author, 30_023, NOW - 5, "older", tag("d", "article"))).status()).isEqualTo(Status.OUTDATED);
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
        assertThat(store.count(List.of(filter().setKinds(kinds(1)).build())).count()).isEqualTo(8);
        assertThat(store.count(List.of(filter().setSince(NOW - 2).build())).count()).isEqualTo(3);
        assertThat(store.count(List.of(filter().addTags(tagFilter("e", target)).setAuthors(ids(author)).build())).count()).isEqualTo(6);
        assertThat(store.count(List.of(filter().setKinds(kinds()).build())).count()).isZero();
    }
}
