package org.tbk.nostr.store.testing;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.TagValue;
import org.tbk.nostr.store.CountResult;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.IngestResult;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.util.MoreFilters;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.tbk.nostr.store.testing.TestEvents.hex;
import static org.tbk.nostr.store.testing.TestEvents.idHex;
import static org.tbk.nostr.store.testing.TestEvents.tag;

/**
 * Checks every filter shape against a brute-force matcher on random events.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
public abstract class AbstractFilterConformanceTest {
    private static final long NOW = 1_700_000_000L;
    private static final int EVENTS = 3_000;
    private static final int[] KINDS = {1, 6, 7, 1111, 9735, 40_000};
    private static final String[] LETTERS = {"e", "p", "t", "E", "r"};

    private final AtomicLong clock = new AtomicLong(NOW);
    private final Random random = new Random(20261212);
    private final List<byte[]> authors = new ArrayList<>();
    private final Map<String, List<String>> tagValues = new LinkedHashMap<>();
    // in the order they have been stored
    private final List<Event> events = new ArrayList<>();
    private final Map<String, Integer> order = new LinkedHashMap<>();

    private EventStore store;
    // on the same database
    private EventStore strictStore;

    protected abstract StoreTestSupport support();

    private StoreConfig.Builder config() {
        return StoreConfig.builder().clock(clock::get).maxLimit(500).defaultLimit(40);
    }

    @BeforeAll
    void storeRandomEvents() {
        store = support().open(config().build());
        strictStore = support().reopen(config().strictTieOrder(true).build());

        for (int i = 0; i < 25; i++) {
            authors.add(TestEvents.bytes(random, 32));
        }
        for (String letter : LETTERS) {
            List<String> values = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                values.add(hex(TestEvents.bytes(random, 32)));
            }
            // values that are not packed: short, uppercase hex, longer than the verbatim limit, not UTF-8, empty
            // CHECKSTYLE IGNORE AvoidEscapedUnicodeCharacters FOR NEXT 1 LINES
            values.addAll(List.of("nostr", "ABCDEF", "x".repeat(200), "äöü 😀", "lone \ud83d", "",
                    "y".repeat(200)));
            tagValues.put(letter, values);
        }

        List<Event> batch = new ArrayList<>();
        for (int i = 0; i < EVENTS; i++) {
            List<TagValue> tags = new ArrayList<>();
            int tagCount = random.nextInt(5);
            for (int t = 0; t < tagCount; t++) {
                String letter = LETTERS[random.nextInt(LETTERS.length)];
                tags.add(tag(letter, pick(tagValues.get(letter)), "extra"));
            }
            if (random.nextInt(10) == 0) {
                tags.add(tag("alt", "not indexed"));
                tags.add(tag("p"));
            }
            if (random.nextInt(20) == 0) {
                // expires before the queries run
                tags.add(tag("expiration", Long.toString(NOW + 1 + random.nextInt(50))));
            }
            // few distinct timestamps: many ties
            long createdAt = NOW - random.nextInt(400);
            batch.add(TestEvents.event(pick(authors), KINDS[random.nextInt(KINDS.length)], createdAt, "event " + i, tags));
        }
        for (int i = 0; i < batch.size(); i += 500) {
            List<Event> chunk = batch.subList(i, Math.min(batch.size(), i + 500));
            assertThat(store.ingestAll(chunk)).allMatch(IngestResult::isStored);
        }
        events.addAll(batch);
        for (int i = 0; i < events.size(); i++) {
            order.put(idHex(events.get(i)), i);
        }
        clock.set(NOW + 100);
    }

    @AfterAll
    void closeStore() {
        if (strictStore != null) {
            strictStore.close();
        }
        if (store != null) {
            store.close();
        }
    }

    private <T> T pick(List<T> values) {
        return values.get(random.nextInt(values.size()));
    }

    @Test
    void itShouldAnswerSingleFiltersLikeTheMatcher() {
        for (int i = 0; i < 1_500; i++) {
            Filter filter = randomFilter();
            assertLikeTheMatcher("filter %d: %s".formatted(i, filter), List.of(filter));
        }
    }

    @Test
    void itShouldAnswerSeveralFiltersLikeTheMatcher() {
        for (int i = 0; i < 300; i++) {
            List<Filter> filters = new ArrayList<>();
            int count = 2 + random.nextInt(3);
            for (int f = 0; f < count; f++) {
                filters.add(randomFilter());
            }
            assertLikeTheMatcher("filters %d: %s".formatted(i, filters), filters);
        }
    }

    @Test
    void itShouldAnswerEveryShapeWithoutLimit() {
        // each combination of the optional conditions, with values that match many events
        for (int shape = 0; shape < 64; shape++) {
            Filter.Builder filter = Filter.newBuilder().setLimit(500);
            if ((shape & 1) != 0) {
                filter.setAuthors(TestEvents.ids(authors.get(0), authors.get(1), authors.get(2), authors.get(3), authors.get(4), authors.get(5)));
            }
            if ((shape & 2) != 0) {
                filter.setKinds(TestEvents.kinds(1, 7, 6));
            }
            if ((shape & 4) != 0) {
                filter.addTags(TestEvents.tagFilter("e", tagValues.get("e").subList(0, 8).toArray(String[]::new)));
            }
            if ((shape & 8) != 0) {
                filter.addTags(TestEvents.tagFilter("p", tagValues.get("p").toArray(String[]::new)));
            }
            if ((shape & 16) != 0) {
                filter.setSince(NOW - 300);
            }
            if ((shape & 32) != 0) {
                filter.setUntil(NOW - 50);
            }
            assertLikeTheMatcher("shape %d: %s".formatted(shape, filter), List.of(filter.build()));
        }
    }

    private Filter randomFilter() {
        Filter.Builder filter = Filter.newBuilder();
        if (random.nextInt(6) == 0) {
            byte[][] ids = new byte[1 + random.nextInt(5)][];
            for (int i = 0; i < ids.length; i++) {
                ids[i] = random.nextInt(4) == 0 ? TestEvents.bytes(random, 32) : pick(events).getId().toByteArray();
            }
            filter.setIds(TestEvents.ids(ids));
        }
        if (random.nextInt(3) == 0) {
            byte[][] values = new byte[random.nextInt(8) == 0 ? 0 : 1 + random.nextInt(5)][];
            for (int i = 0; i < values.length; i++) {
                values[i] = random.nextInt(8) == 0 ? TestEvents.bytes(random, 32) : pick(authors);
            }
            filter.setAuthors(TestEvents.ids(values));
        }
        if (random.nextInt(2) == 0) {
            int[] values = new int[random.nextInt(10) == 0 ? 0 : 1 + random.nextInt(3)];
            for (int i = 0; i < values.length; i++) {
                values[i] = random.nextInt(8) == 0 ? 2 : KINDS[random.nextInt(KINDS.length)];
            }
            filter.setKinds(TestEvents.kinds(values));
        }
        int tagFilters = random.nextInt(3) == 0 ? 0 : 1 + random.nextInt(3) / 2;
        for (int t = 0; t < tagFilters; t++) {
            String letter = LETTERS[random.nextInt(LETTERS.length)];
            String[] values = new String[random.nextInt(12) == 0 ? 0 : 1 + random.nextInt(4)];
            for (int i = 0; i < values.length; i++) {
                values[i] = random.nextInt(10) == 0 ? "unknown" : pick(tagValues.get(letter));
            }
            filter.addTags(TestEvents.tagFilter(letter, values));
        }
        if (random.nextInt(4) == 0) {
            filter.setSince(NOW - random.nextInt(450));
        }
        if (random.nextInt(4) == 0) {
            filter.setUntil(NOW - random.nextInt(450));
        }
        if (random.nextInt(3) != 0) {
            filter.setLimit(random.nextInt(60));
        }
        return filter.build();
    }

    private void assertLikeTheMatcher(String description, List<Filter> filters) {
        assertThat(actual(store, filters)).as(description).isEqualTo(expected(filters, false));
        assertThat(actual(strictStore, filters)).as("with strict tie order, %s", description).isEqualTo(expected(filters, true));

        // limits do not count; an event may be counted more than once, if the result says so
        long matching = events.stream()
                .filter(it -> filters.stream().anyMatch(filter -> MoreFilters.matches(it, filter)))
                .filter(it -> !isExpired(it, clock.get()))
                .count();
        CountResult count = store.count(filters);
        if (count.approximate()) {
            assertThat(count.count()).as("count of %s", description).isGreaterThanOrEqualTo(matching);
        } else {
            assertThat(count.count()).as("count of %s", description).isEqualTo(matching);
        }
    }

    private static List<String> actual(EventStore store, List<Filter> filters) {
        return store.query(filters).stream().map(it -> hex(it.id())).toList();
    }

    /**
     * Per filter: the matching events that are not expired, newest first, cut at the limit: on equal timestamps
     * the ones stored last first, or the lowest ids if the tie order is strict. Then merged, newest first, lowest
     * id first.
     */
    private List<String> expected(List<Filter> filters, boolean strictTieOrder) {
        long now = clock.get();
        Comparator<Event> newestFirst = Comparator.comparingLong(Event::getCreatedAt).reversed();
        Comparator<Event> lowestIdFirst = newestFirst.thenComparing(it -> it.getId().toByteArray(), Arrays::compareUnsigned);
        Comparator<Event> storedLastFirst = newestFirst.thenComparing(it -> -order.get(idHex(it)));
        Map<String, Event> merged = new LinkedHashMap<>();
        for (Filter filter : filters) {
            int limit = filter.hasLimit() ? filter.getLimit() : 40;
            events.stream()
                    .filter(it -> MoreFilters.matches(it, filter))
                    .filter(it -> !isExpired(it, now))
                    .sorted(strictTieOrder ? lowestIdFirst : storedLastFirst)
                    .limit(limit)
                    .forEach(it -> merged.putIfAbsent(idHex(it), it));
        }
        return merged.values().stream().sorted(lowestIdFirst).map(TestEvents::idHex).toList();
    }

    private static boolean isExpired(Event event, long now) {
        return event.getTagsList().stream()
                .filter(it -> "expiration".equals(it.getName()))
                .anyMatch(it -> Long.parseLong(it.getValues(0)) <= now);
    }
}
