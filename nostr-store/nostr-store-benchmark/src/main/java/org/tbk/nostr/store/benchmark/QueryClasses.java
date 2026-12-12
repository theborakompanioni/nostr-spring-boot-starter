package org.tbk.nostr.store.benchmark;

import tools.jackson.jr.ob.JSON;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * The query classes of the benchmark, with their filters built from the manifest of a data set.
 */
final class QueryClasses {

    /**
     * A named class of requests.
     *
     * @param filters the variations of the filter of this class, as JSON: requests rotate through them
     */
    record QueryClass(String name, List<String> filters) {

        QueryClass {
            filters = List.copyOf(filters);
        }
    }

    private static final long SEVEN_DAYS = 7 * 86_400L;

    private QueryClasses() {
        throw new UnsupportedOperationException();
    }

    static Map<String, Object> readManifest(String file) throws IOException {
        return JSON.std.mapFrom(Files.readString(Path.of(file), StandardCharsets.UTF_8));
    }

    static List<QueryClass> of(Map<String, Object> manifest) throws IOException {
        List<String> known = strings(manifest, "knownEventIds");
        List<String> low = strings(manifest, "lowActivityAuthors");
        List<String> feed = strings(manifest, "feedAuthors");
        List<String> hot = strings(manifest, "hotP");
        List<String> viral = strings(manifest, "viralEvents");
        String mostActive = String.valueOf(manifest.get("mostActiveAuthor"));
        Map<?, ?> tags = (Map<?, ?>) manifest.get("coOccurringTags");
        Map<?, ?> authorAndP = (Map<?, ?>) manifest.get("authorAndP");
        long since = ((Number) manifest.get("timeEnd")).longValue() - SEVEN_DAYS;
        List<String> all = List.copyOf(new LinkedHashSet<>(concat(feed, low)));
        List<String> profiles = List.copyOf(new LinkedHashSet<>(concat(low, feed)));

        List<QueryClass> classes = new ArrayList<>();
        classes.add(new QueryClass("ids10", windows(known, 10, 20).stream().map(it -> filter("ids", it)).toList()));
        classes.add(new QueryClass("profiles500", windows(profiles, 500, 5).stream().map(it -> filter("authors", it, "kinds", List.of(0), "limit", 500)).toList()));
        classes.add(new QueryClass("feed500", windows(low, 500, 4).stream()
                .map(it -> filter("authors", it, "kinds", List.of(1, 6), "limit", 100)).toList()));
        classes.add(new QueryClass("feed500-since7d", windows(low, 500, 4).stream()
                .map(it -> filter("authors", it, "kinds", List.of(1, 6), "since", since, "limit", 100)).toList()));
        classes.add(new QueryClass("notifications", hot.stream()
                .map(it -> filter("#p", List.of(it), "kinds", List.of(1, 6, 7, 9735), "limit", 50)).toList()));
        classes.add(new QueryClass("reactions", viral.stream().map(it -> filter("#e", List.of(it), "kinds", List.of(7), "limit", 500)).toList()));
        classes.add(new QueryClass("kinds-feed", List.of(filter("kinds", List.of(1, 7), "limit", 100))));
        classes.add(new QueryClass("unfiltered", List.of(filter("limit", 100))));
        classes.add(new QueryClass("tag-no-kinds", hot.stream().map(it -> filter("#p", List.of(it), "limit", 100)).toList()));
        classes.add(new QueryClass("author-no-kinds", List.of(filter("authors", List.of(mostActive), "limit", 100))));
        classes.add(new QueryClass("two-tags", List.of(
                filter("#p", List.of(tags.get("p")), "#t", List.of(tags.get("t")), "kinds", List.of(1), "limit", 20))));
        classes.add(new QueryClass("tag-authors", windows(feed, 20, 5).stream()
                .map(it -> filter("#p", List.of(authorAndP.get("p")), "authors", concat(List.of(String.valueOf(authorAndP.get("author"))), it), "limit", 50))
                .toList()));
        classes.add(new QueryClass("feed2000", List.of(filter("authors", feed, "kinds", List.of(1, 6, 7), "limit", 100))));
        classes.add(new QueryClass("limit5000", List.of(filter("kinds", List.of(1), "limit", 5_000))));
        classes.add(new QueryClass("followers", hot.stream().map(it -> filter("#p", List.of(it), "kinds", List.of(3), "limit", 500)).toList()));
        classes.add(new QueryClass("adversarial-5000-ranges", List.of(
                filter("authors", all.subList(0, Math.min(2_500, all.size())), "kinds", List.of(1, 7), "limit", 100))));
        for (QueryClass queryClass : classes) {
            if (queryClass.filters().isEmpty()) {
                throw new IOException("The manifest has no values for query class '%s'".formatted(queryClass.name()));
            }
        }
        return classes;
    }

    private static List<String> strings(Map<String, Object> manifest, String key) throws IOException {
        if (!(manifest.get(key) instanceof List<?> values)) {
            throw new IOException("The manifest has no list '%s'".formatted(key));
        }
        return values.stream().map(String::valueOf).toList();
    }

    private static List<String> concat(List<String> first, List<String> second) {
        List<String> result = new ArrayList<>(first);
        result.addAll(second);
        return result;
    }

    /**
     * Returns up to {@code max} consecutive windows of {@code size} values; a shorter list yields one window with all values.
     */
    private static List<List<String>> windows(List<String> values, int size, int max) {
        List<List<String>> windows = new ArrayList<>();
        if (values.isEmpty()) {
            return windows;
        }
        if (values.size() < size) {
            windows.add(values);
        }
        for (int start = 0; start + size <= values.size() && windows.size() < max; start += size) {
            windows.add(values.subList(start, start + size));
        }
        return windows;
    }

    private static String filter(Object... keysAndValues) {
        Map<String, Object> filter = new LinkedHashMap<>();
        for (int i = 0; i < keysAndValues.length; i += 2) {
            filter.put(String.valueOf(keysAndValues[i]), keysAndValues[i + 1]);
        }
        return JSON.std.asString(filter);
    }
}
