package org.tbk.nostr.example.relay;

import com.google.protobuf.ByteString;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.nips.Nip9;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.template.NostrTemplate;
import org.tbk.nostr.util.MoreEvents;
import org.tbk.nostr.util.MoreSubscriptionIds;
import org.tbk.nostr.util.MoreTags;

import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

/**
 * Tests for REQ filters, executed against all supported databases.
 */
final class NostrRelayFilterTestBase {

    private static final SecureRandom random = new SecureRandom();

    private NostrRelayFilterTestBase() {
        throw new UnsupportedOperationException();
    }

    private static String randomHex() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static void sendAll(NostrTemplate nostrTemplate, List<Event> events) {
        // events are sent (and stored) one after another: allow enough time for large batches on slow machines
        List<OkResponse> oks = nostrTemplate.send(events)
                .collectList()
                .blockOptional(Duration.ofSeconds(60))
                .orElseThrow();
        assertThat(oks.stream().filter(OkResponse::getSuccess).count(), is((long) events.size()));
    }

    private static List<Event> fetch(NostrTemplate nostrTemplate, Filter filter) {
        return nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(filter)
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(10))
                .orElseThrow();
    }

    private static TagFilter tagFilter(String name, String... values) {
        return TagFilter.newBuilder().setName(name).addAllValues(List.of(values)).build();
    }

    /**
     * NIP-01: "All conditions of a filter that are specified must match for an event for it to pass the filter."
     * Multiple tag conditions (e.g. "#e" and "#p") must be combined with AND.
     */
    static void itShouldCombineMultipleTagFiltersWithAnd(NostrTemplate nostrTemplate) {
        Signer signer = SimpleSigner.random();
        String eValue = randomHex();
        // must be a valid public key
        String pValue = SimpleSigner.random().getPublicKey().value.toHex();

        Event matching = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "both")
                .addTags(MoreTags.e(eValue))
                .addTags(MoreTags.p(pValue)));
        Event onlyE = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "only e")
                .addTags(MoreTags.e(eValue)));
        Event onlyP = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "only p")
                .addTags(MoreTags.p(pValue)));
        sendAll(nostrTemplate, List.of(matching, onlyE, onlyP));

        Filter filter = Filter.newBuilder()
                .addTags(tagFilter("e", eValue))
                .addTags(tagFilter("p", pValue))
                .build();

        assertThat(fetch(nostrTemplate, filter), contains(matching));
        assertThat(fetch(nostrTemplate, filter.toBuilder().setLimit(10).build()), contains(matching));

        // combined with authors (tags are queried differently in this case)
        Filter filterWithAuthor = filter.toBuilder().setAuthors(IdList.newBuilder().addValues(matching.getPubkey())).build();
        assertThat(fetch(nostrTemplate, filterWithAuthor), contains(matching));
        assertThat(fetch(nostrTemplate, filterWithAuthor.toBuilder().setLimit(10).build()), contains(matching));
    }

    /**
     * Kinds, since and until are applied to tag filters, too (inclusive, NIP-01 order, limits) - with and without
     * other conditions (tags are queried differently in these cases).
     */
    static void itShouldApplyKindsAndTimeToTagFilters(NostrTemplate nostrTemplate) {
        Signer signer = SimpleSigner.random();
        String value = randomHex();

        int[] kinds = {1, 7, 1, 7, 1, 1, 1};
        // the last two events share a timestamp: ordered by id then
        long[] createdAt = {1_000L, 1_001L, 1_002L, 1_003L, 1_004L, 1_005L, 1_005L};
        List<Event> matching = IntStream.range(0, kinds.length)
                .mapToObj(i -> MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM" + i)
                        .setKind(kinds[i])
                        .setCreatedAt(createdAt[i])
                        .addTags(MoreTags.named("z", value))))
                .toList();
        List<Event> others = List.of(
                MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "other value")
                        .setCreatedAt(1_003L)
                        .addTags(MoreTags.named("z", randomHex()))),
                MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "other tag name")
                        .setCreatedAt(1_003L)
                        .addTags(TagValue.newBuilder().setName("zz").addValues(value))),
                MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "value at another position")
                        .setCreatedAt(1_003L)
                        .addTags(TagValue.newBuilder().setName("z").addValues(randomHex()).addValues(value)))
        );
        sendAll(nostrTemplate, Stream.concat(matching.stream(), others.stream()).toList());

        List<Filter> filters = List.of(
                Filter.newBuilder().build(),
                Filter.newBuilder().setKinds(KindList.newBuilder().addValues(1)).build(),
                Filter.newBuilder().setKinds(KindList.newBuilder().addValues(7).addValues(1)).build(),
                Filter.newBuilder().setKinds(KindList.newBuilder().addValues(30023)).build(),
                Filter.newBuilder().setSince(1_002L).build(),
                Filter.newBuilder().setUntil(1_003L).build(),
                Filter.newBuilder().setSince(1_001L).setUntil(1_004L).setKinds(KindList.newBuilder().addValues(7)).build(),
                Filter.newBuilder().setSince(1_005L).setUntil(1_005L).build()
        );
        for (Filter base : filters) {
            for (Filter withOthers : List.of(base, base.toBuilder().setAuthors(IdList.newBuilder().addValues(matching.getFirst().getPubkey())).build())) {
                Filter filter = withOthers.toBuilder().addTags(tagFilter("z", value)).build();
                List<Event> expected = matching.stream()
                        .filter(it -> !filter.hasKinds() || filter.getKinds().getValuesList().contains(it.getKind()))
                        .filter(it -> !filter.hasSince() || it.getCreatedAt() >= filter.getSince())
                        .filter(it -> !filter.hasUntil() || it.getCreatedAt() <= filter.getUntil())
                        .sorted(Comparator.comparingLong(Event::getCreatedAt).reversed()
                                .thenComparing(it -> HexFormat.of().formatHex(it.getId().toByteArray())))
                        .toList();

                assertThat(filter.toString(), fetch(nostrTemplate, filter), is(expected));
                for (int limit : new int[]{1, 2, 3, 10}) {
                    assertNewestOf(filter + " limit " + limit, fetch(nostrTemplate, filter.toBuilder().setLimit(limit).build()),
                            expected, limit);
                }
            }
        }
    }

    /**
     * The newest events in NIP-01 order. Which events of the oldest returned timestamp are included is not defined,
     * if the limit does not cover all of them.
     *
     * @param expected all matching events in NIP-01 order
     */
    static void assertNewestOf(String reason, List<Event> actual, List<Event> expected, int limit) {
        assertThat(reason, actual, hasSize(Math.min(limit, expected.size())));
        if (actual.isEmpty()) {
            return;
        }
        long oldest = actual.getLast().getCreatedAt();
        List<Event> newer = expected.stream().filter(it -> it.getCreatedAt() > oldest).toList();
        assertThat(reason, actual.subList(0, newer.size()), is(newer));
        assertThat(reason, actual, is(expected.stream().filter(actual::contains).toList()));
    }

    /**
     * NIP-01: "If any of these lists is empty, no event can satisfy that condition" - also combined with tag filters.
     */
    static void itShouldMatchNoEventsWithEmptyListsAndTagFilters(NostrTemplate nostrTemplate) {
        Signer signer = SimpleSigner.random();
        String value = randomHex();
        Event event = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM")
                .addTags(MoreTags.named("z", value)));
        sendAll(nostrTemplate, List.of(event));

        Filter filter = Filter.newBuilder().addTags(tagFilter("z", value)).build();
        assertThat(fetch(nostrTemplate, filter), contains(event));

        assertThat(fetch(nostrTemplate, filter.toBuilder().setKinds(KindList.newBuilder()).build()), is(empty()));
        assertThat(fetch(nostrTemplate, filter.toBuilder().setKinds(KindList.newBuilder()).setLimit(10).build()), is(empty()));
        assertThat(fetch(nostrTemplate, filter.toBuilder().addTags(tagFilter("y")).build()), is(empty()));
        assertThat(fetch(nostrTemplate, Filter.newBuilder().addTags(tagFilter("z")).setLimit(10).build()), is(empty()));
        assertThat(fetch(nostrTemplate, Filter.newBuilder().addTags(tagFilter("z")).setAuthors(IdList.newBuilder().addValues(event.getPubkey())).build()), is(empty()));
    }

    /**
     * Deleted events are never returned. Single tag filters might return fewer events than their limit then.
     */
    static void itShouldNotReturnDeletedEventsForTagFilters(NostrTemplate nostrTemplate) {
        Signer signer = SimpleSigner.random();
        String value = randomHex();
        Event older = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "older")
                .setCreatedAt(1_000L)
                .addTags(MoreTags.named("z", value)));
        Event newer = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "newer")
                .setCreatedAt(1_001L)
                .addTags(MoreTags.named("z", value)));
        sendAll(nostrTemplate, List.of(older, newer, MoreEvents.finalize(signer, Nip9.createDeletionEventForEvent(newer))));

        Filter filter = Filter.newBuilder().addTags(tagFilter("z", value)).build();
        assertThat(fetch(nostrTemplate, filter), contains(older));
        assertThat(fetch(nostrTemplate, filter.toBuilder().setLimit(10).build()), contains(older));
        assertThat(fetch(nostrTemplate, filter.toBuilder().setLimit(1).build()), not(hasItem(newer)));
    }

    /**
     * Filters without limit are combined into one query (sharing the default limit): each must find its events.
     */
    static void itShouldCombineSeveralTagFiltersWithoutLimit(NostrTemplate nostrTemplate) {
        Signer signer = SimpleSigner.random();
        String value0 = randomHex();
        String value1 = randomHex();
        Event event0 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM0")
                .setCreatedAt(1_000L)
                .addTags(MoreTags.named("z", value0)));
        Event event1 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM1")
                .setCreatedAt(1_001L)
                .addTags(MoreTags.named("y", value1)));
        sendAll(nostrTemplate, List.of(event0, event1));

        List<Event> events = nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(Filter.newBuilder().addTags(tagFilter("z", value0)))
                        .addFilters(Filter.newBuilder().addTags(tagFilter("y", value1)).setKinds(KindList.newBuilder().addValues(1)))
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(10))
                .orElseThrow();

        assertThat(events, contains(event1, event0));
    }

    /**
     * Events matching more than one value of a tag filter (or having the same tag multiple times)
     * must be returned exactly once - with and without a limit.
     */
    static void itShouldReturnEventsMatchingMultipleTagValuesOnlyOnce(NostrTemplate nostrTemplate) {
        Signer signer = SimpleSigner.random();
        String eValue0 = randomHex();
        String eValue1 = randomHex();

        Event event0 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM0")
                .setCreatedAt(1_000_000_000L)
                .addTags(MoreTags.e(eValue0))
                .addTags(MoreTags.e(eValue1))
                .addTags(MoreTags.e(eValue0)));
        Event event1 = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM1")
                .setCreatedAt(1_000_000_001L)
                .addTags(MoreTags.e(eValue0))
                .addTags(MoreTags.e(eValue1)));
        sendAll(nostrTemplate, List.of(event0, event1));

        Filter filter = Filter.newBuilder()
                .addTags(tagFilter("e", eValue0, eValue1))
                .build();

        // newest first
        assertThat(fetch(nostrTemplate, filter), contains(event1, event0));
        assertThat(fetch(nostrTemplate, filter.toBuilder().setLimit(2).build()), contains(event1, event0));
        assertThat(fetch(nostrTemplate, filter.toBuilder().setLimit(1).build()), contains(event1));

        // combined with authors (tags are queried differently in this case)
        Filter filterWithAuthor = filter.toBuilder().setAuthors(IdList.newBuilder().addValues(event0.getPubkey())).build();
        assertThat(fetch(nostrTemplate, filterWithAuthor), contains(event1, event0));
        assertThat(fetch(nostrTemplate, filterWithAuthor.toBuilder().setLimit(2).build()), contains(event1, event0));
        assertThat(fetch(nostrTemplate, filterWithAuthor.toBuilder().setLimit(1).build()), contains(event1));
    }

    static void itShouldFilterByIdsAuthorsAndKinds(NostrTemplate nostrTemplate) {
        Signer signer0 = SimpleSigner.random();
        Signer signer1 = SimpleSigner.random();

        Event event0 = MoreEvents.finalize(signer0, Nip1.createTextNote(signer0.getPublicKey(), "GM0").setCreatedAt(1_000_000_000L));
        Event event1 = MoreEvents.finalize(signer1, Nip1.createTextNote(signer1.getPublicKey(), "GM1").setCreatedAt(1_000_000_001L));
        Event event2 = MoreEvents.finalize(signer1, Nip1.createTextNote(signer1.getPublicKey(), "GM2").setCreatedAt(1_000_000_002L).setKind(42));
        sendAll(nostrTemplate, List.of(event0, event1, event2));

        Filter byIds = Filter.newBuilder()
                .setIds(IdList.newBuilder().addValues(event0.getId()).addValues(event2.getId()))
                .build();
        assertThat(fetch(nostrTemplate, byIds), contains(event2, event0));

        Filter byAuthors = Filter.newBuilder()
                .setAuthors(IdList.newBuilder().addValues(event0.getPubkey()).addValues(event1.getPubkey()))
                .build();
        assertThat(fetch(nostrTemplate, byAuthors), contains(event2, event1, event0));

        Filter byAuthorsAndKinds = byAuthors.toBuilder()
                .setKinds(KindList.newBuilder().addValues(42).addValues(4242))
                .build();
        assertThat(fetch(nostrTemplate, byAuthorsAndKinds), contains(event2));

        Filter byAuthorsAndKindsWithLimit = byAuthors.toBuilder()
                .setKinds(KindList.newBuilder().addValues(1))
                .setLimit(1)
                .build();
        assertThat(fetch(nostrTemplate, byAuthorsAndKindsWithLimit), contains(event1));

        Filter none = Filter.newBuilder()
                .setIds(IdList.newBuilder().addValues(ByteString.fromHex(randomHex())))
                .build();
        assertThat(fetch(nostrTemplate, none), is(empty()));
    }

    /**
     * Tag values exceeding the maximum size of btree index entries (~2.7kb in postgres) must be accepted
     * and be queryable (random hex is used, as it is barely compressible).
     */
    static void itShouldAcceptAndFindEventsWithLargeTagValues(NostrTemplate nostrTemplate) {
        Signer signer = SimpleSigner.random();
        String largeValue0 = IntStream.range(0, 94).mapToObj(i -> randomHex()).collect(Collectors.joining()).substring(0, 3000);
        String largeValue1 = IntStream.range(0, 94).mapToObj(i -> randomHex()).collect(Collectors.joining()).substring(0, 3000);

        Event event = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "large tags")
                .addTags(MoreTags.named("description", largeValue0))
                .addTags(MoreTags.named("t", largeValue1)));
        // same prefix (tag values are indexed by prefix on postgres), but a different value: must not match
        String otherValue1 = largeValue1.substring(0, 2999) + (largeValue1.endsWith("0") ? "1" : "0");
        Event other = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "same prefix")
                .addTags(MoreTags.named("t", otherValue1)));
        sendAll(nostrTemplate, List.of(event, other));

        Filter filter = Filter.newBuilder()
                .addTags(tagFilter("t", largeValue1))
                .build();
        assertThat(fetch(nostrTemplate, filter), contains(event));
    }

    /**
     * An empty filter matches all events - also when combined with other filters.
     */
    static void itShouldMatchAllEventsWithEmptyFilter(NostrTemplate nostrTemplate) {
        Signer signer = SimpleSigner.random();
        // far in the future and unique: both events must be among the newest events, regardless of existing data
        long createdAt = 9_000_000_000L + random.nextInt(1_000_000_000);
        Event older = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "older").setCreatedAt(createdAt));
        Event newest = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "newest").setCreatedAt(createdAt + 1));
        sendAll(nostrTemplate, List.of(older, newest));

        List<Event> events = nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(Filter.newBuilder().setIds(IdList.newBuilder().addValues(older.getId())).build())
                        .addFilters(Filter.newBuilder().build())
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(10))
                .orElseThrow();

        assertThat(events, hasItems(newest, older));
    }

    static void itShouldFindEventsByNonAsciiTagValues(NostrTemplate nostrTemplate) {
        Signer signer = SimpleSigner.random();
        String value = "café ☕ 𝄞 " + randomHex();

        Event event = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "non ascii")
                .addTags(MoreTags.named("t", value)));
        sendAll(nostrTemplate, List.of(event));

        assertThat(fetch(nostrTemplate, Filter.newBuilder().addTags(tagFilter("t", value)).build()), contains(event));
        assertThat(fetch(nostrTemplate, Filter.newBuilder().addTags(tagFilter("t", value, randomHex())).build()), contains(event));
    }

    /**
     * Large results are fetched in batches - all events must still be returned exactly once and in order.
     */
    static void itShouldReturnLargeResultsCompletelyAndInOrder(NostrTemplate nostrTemplate) {
        Signer signer = SimpleSigner.random();
        int eventCount = 250;
        List<Event> events = IntStream.range(0, eventCount)
                .mapToObj(i -> MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM" + i)
                        .setCreatedAt(1_000_000_000L + i)))
                .toList();
        sendAll(nostrTemplate, events);

        List<Event> newestFirst = events.reversed();
        Filter byAuthor = Filter.newBuilder().setAuthors(IdList.newBuilder().addValues(events.getFirst().getPubkey())).build();

        assertThat(fetch(nostrTemplate, byAuthor.toBuilder().setLimit(eventCount).build()), is(newestFirst));
        assertThat(fetch(nostrTemplate, byAuthor.toBuilder().setLimit(150).build()), is(newestFirst.subList(0, 150)));

        // multiple (overlapping) filters
        List<Event> fetched = nostrTemplate.fetchEvents(ReqRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addFilters(byAuthor.toBuilder().setLimit(120).build())
                        .addFilters(byAuthor.toBuilder().setUntil(1_000_000_000L + 99).setLimit(100).build())
                        .addFilters(byAuthor.toBuilder().setKinds(KindList.newBuilder().addValues(1)).setLimit(50).build())
                        .build())
                .collectList()
                .blockOptional(Duration.ofSeconds(10))
                .orElseThrow();
        assertThat(fetched, is(Stream.concat(newestFirst.subList(0, 120).stream(), newestFirst.subList(150, 250).stream()).toList()));
    }

    /**
     * Timestamps of filters can be arbitrarily large (non-negative integers): they must not lead to errors, but be
     * answered with the matching events (a huge {@code until} matches all events, a huge {@code since} none).
     */
    static void itShouldAnswerFiltersWithHugeTimestamps(NostrTemplate nostrTemplate) {
        Signer signer = SimpleSigner.random();
        Event event = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM"));
        sendAll(nostrTemplate, List.of(event));

        Filter byAuthor = Filter.newBuilder().setAuthors(IdList.newBuilder().addValues(event.getPubkey())).build();
        for (long huge : List.of(253_402_300_800L /* year 10000 */, 9_224_286_393_600L /* year 294277 */,
                Instant.MAX.getEpochSecond(), Long.MAX_VALUE)) {
            assertThat("until " + huge, fetch(nostrTemplate, byAuthor.toBuilder().setUntil(huge).build()), is(List.of(event)));
            assertThat("since " + huge, fetch(nostrTemplate, byAuthor.toBuilder().setSince(huge).build()), is(List.of()));
        }
    }
}
