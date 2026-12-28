package org.tbk.nostr.store.benchmark;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.TagValue;
import org.tbk.nostr.proto.json.JsonReader;
import org.tbk.nostr.util.MoreEvents;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

class EventGeneratorTest {

    private static final int EVENTS = 4_000;

    private static byte[] data;

    private static Map<String, Object> manifest;

    private static List<Event> events;

    @BeforeAll
    static void generate() throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        manifest = EventGenerator.generate(EVENTS, 21, 4, out, written -> { });
        data = out.toByteArray();
        events = new String(data, StandardCharsets.UTF_8).lines().map(it -> JsonReader.fromJson(it, Event.newBuilder())).toList();
    }

    @Test
    void itShouldGenerateTheSameDataForTheSameSeed() throws IOException {
        ByteArrayOutputStream again = new ByteArrayOutputStream();
        Map<String, Object> manifestAgain = EventGenerator.generate(EVENTS, 21, 1, again, written -> { });

        assertThat(again.toByteArray()).isEqualTo(data);
        assertThat(manifestAgain).isEqualTo(manifest);
    }

    @Test
    void itShouldGenerateOtherDataForAnotherSeed() throws IOException {
        ByteArrayOutputStream other = new ByteArrayOutputStream();
        EventGenerator.generate(EVENTS, 22, 4, other, written -> { });

        assertThat(other.toByteArray()).isNotEqualTo(data);
    }

    @Test
    void itShouldGenerateEventsWithValidIdsAndSignatures() {
        assertThat(events).hasSize(EVENTS);
        assertThat(events.stream().map(Event::getId).distinct()).hasSize(EVENTS);
        assertThat(events).allSatisfy(it -> assertThat(MoreEvents.hasValidSignature(it)).isTrue());
    }

    @Test
    void itShouldGenerateEventsRelaysAccept() {
        assertThat(events).allSatisfy(it -> {
            assertThat(it.getCreatedAt()).isGreaterThan(1_000L).isLessThanOrEqualTo(EventGenerator.TIME_END + 1);
            assertThat(it.getKind()).isIn(0, 1, 3, 5, 6, 7, 30_023);
            assertThat(it.getTagsList()).extracting(TagValue::getName).doesNotContain("expiration", "-");
            assertThat(it.getTagsList()).allSatisfy(tag -> assertThat(tag.getValuesCount()).isPositive());
        });
        assertThat(events.stream().map(Event::getKind).collect(Collectors.toSet())).containsExactlyInAnyOrder(0, 1, 3, 5, 6, 7, 30_023);
        assertThat(events.stream().filter(it -> it.getKind() == 30_023)).allSatisfy(it -> assertThat(values(it, "d")).hasSize(1));
        assertThat(events.stream().filter(it -> it.getKind() == 6 || it.getKind() == 7)).allSatisfy(it -> {
            assertThat(values(it, "e")).hasSize(1);
            assertThat(values(it, "p")).hasSize(1);
        });
    }

    @Test
    void itShouldReferenceEarlierEventsAndTheirAuthors() {
        Map<String, Event> earlier = new HashMap<>();
        for (Event event : events) {
            if (event.getKind() != 5 && !values(event, "e").isEmpty()) {
                Event referenced = earlier.get(values(event, "e").get(0));
                assertThat(referenced).isNotNull();
                assertThat(referenced.getKind()).isEqualTo(1);
                assertThat(values(event, "p")).containsExactly(hex(referenced.getPubkey().toByteArray()));
            }
            earlier.put(hex(event.getId().toByteArray()), event);
        }
    }

    @Test
    void itShouldDeleteOwnEarlierEventsOnly() {
        Map<String, Event> earlier = new HashMap<>();
        Set<String> deleted = new HashSet<>();
        int deletions = 0;
        for (Event event : events) {
            if (event.getKind() == 5) {
                deletions++;
                assertThat(values(event, "e")).hasSizeBetween(1, 3).doesNotHaveDuplicates();
                for (String id : values(event, "e")) {
                    assertThat(earlier).containsKey(id);
                    assertThat(earlier.get(id).getPubkey()).isEqualTo(event.getPubkey());
                    assertThat(earlier.get(id).getCreatedAt()).isLessThan(event.getCreatedAt());
                    assertThat(deleted.add(id)).isTrue();
                }
            }
            earlier.put(hex(event.getId().toByteArray()), event);
        }
        assertThat(deletions).isPositive();
        assertThat(deleted).doesNotContainAnyElementsOf(strings("knownEventIds"));
    }

    @Test
    void itShouldDescribeTheDataInTheManifest() {
        Set<String> ids = events.stream().map(it -> hex(it.getId().toByteArray())).collect(Collectors.toSet());
        Set<String> authors = events.stream().map(it -> hex(it.getPubkey().toByteArray())).collect(Collectors.toSet());
        Map<String, Long> eventsPerAuthor = events.stream().collect(Collectors.groupingBy(it -> hex(it.getPubkey().toByteArray()), Collectors.counting()));
        Map<String, Long> referencesPerPubkey = events.stream().flatMap(it -> values(it, "p").stream())
                .collect(Collectors.groupingBy(it -> it, Collectors.counting()));
        Map<String, Long> reactionsPerEvent = events.stream().filter(it -> it.getKind() == 7).flatMap(it -> values(it, "e").stream())
                .collect(Collectors.groupingBy(it -> it, Collectors.counting()));
        long max = eventsPerAuthor.values().stream().mapToLong(Long::longValue).max().orElseThrow();

        assertThat(manifest).containsEntry("seed", 21L).containsEntry("events", (long) EVENTS).containsEntry("bytes", (long) data.length);
        assertThat(manifest.get("timeStart")).isEqualTo(events.stream().mapToLong(Event::getCreatedAt).min().orElseThrow());
        assertThat(manifest.get("timeEnd")).isEqualTo(events.stream().mapToLong(Event::getCreatedAt).max().orElseThrow());
        assertThat(manifest.get("maxTagsPerEvent")).isEqualTo(events.stream().mapToInt(Event::getTagsCount).max().orElseThrow());
        assertThat(eventsPerAuthor).containsEntry((String) manifest.get("mostActiveAuthor"), max);
        assertThat(referencesPerPubkey.get((String) manifest.get("hottestP")))
                .isEqualTo(referencesPerPubkey.values().stream().mapToLong(Long::longValue).max().orElseThrow());
        assertThat(reactionsPerEvent.get((String) manifest.get("viralE")).intValue()).isEqualTo(manifest.get("viralECount"));
        assertThat(reactionsPerEvent.values().stream().mapToLong(Long::longValue).max().orElseThrow())
                .isEqualTo(((Number) manifest.get("viralECount")).longValue());
        assertThat(strings("hotP")).hasSize(50).doesNotHaveDuplicates().startsWith((String) manifest.get("hottestP"));
        assertThat(referencesPerPubkey.keySet()).containsAll(strings("hotP"));
        assertThat(ids).containsAll(strings("viralEvents")).containsAll(strings("knownEventIds"));
        assertThat(strings("knownEventIds")).hasSizeGreaterThanOrEqualTo(10).doesNotHaveDuplicates();
        assertThat(strings("lowActivityAuthors")).hasSize(500).doesNotHaveDuplicates().doesNotContainAnyElementsOf(strings("feedAuthors"));
        assertThat(strings("feedAuthors")).hasSize(500).doesNotHaveDuplicates();
        assertThat(authors).containsAnyElementsOf(strings("lowActivityAuthors")).containsAnyElementsOf(strings("feedAuthors"));

        String hashtag = (String) manifest.get("hotHashtag");
        assertThat(events.stream().filter(it -> values(it, "t").contains(hashtag)).count()).isEqualTo(((Number) manifest.get("hotHashtagCount")).longValue());

        Map<?, ?> tags = (Map<?, ?>) manifest.get("coOccurringTags");
        assertThat(events.stream().filter(it -> it.getKind() == 1 && values(it, "p").contains(tags.get("p")) && values(it, "t").contains(tags.get("t"))).count())
                .isPositive().isEqualTo(((Number) tags.get("count")).longValue());

        Map<?, ?> authorAndP = (Map<?, ?>) manifest.get("authorAndP");
        assertThat(events.stream().filter(it -> hex(it.getPubkey().toByteArray()).equals(authorAndP.get("author")) && values(it, "p").contains(authorAndP.get("p"))).count())
                .isPositive();
    }

    @Test
    void itShouldBuildEveryQueryClassFromTheManifest() throws IOException {
        List<QueryClasses.QueryClass> classes = QueryClasses.of(manifest);

        assertThat(classes).extracting(QueryClasses.QueryClass::name).containsExactly("ids10", "profiles500", "feed500", "feed500-since7d",
                "notifications", "reactions", "kinds-feed", "unfiltered", "tag-no-kinds", "author-no-kinds", "two-tags", "tag-authors", "feed2000",
                "limit5000", "followers", "adversarial-5000-ranges");
        assertThat(classes).allSatisfy(it -> assertThat(it.filters()).isNotEmpty().allSatisfy(filter -> assertThat(filter).startsWith("{").endsWith("}")));
    }

    @SuppressWarnings("unchecked")
    private static List<String> strings(String key) {
        return new ArrayList<>((List<String>) manifest.get(key));
    }

    private static List<String> values(Event event, String tagName) {
        return event.getTagsList().stream().filter(it -> it.getName().equals(tagName)).map(it -> it.getValues(0)).toList();
    }

    private static String hex(byte[] value) {
        return HexFormat.of().formatHex(value);
    }
}
