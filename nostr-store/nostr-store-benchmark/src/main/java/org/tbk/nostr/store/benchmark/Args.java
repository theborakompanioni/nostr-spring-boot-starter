package org.tbk.nostr.store.benchmark;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Command-line options of the form {@code --name value}.
 */
final class Args {

    private final List<String> raw;

    private final Map<String, String> values = new LinkedHashMap<>();

    Args(List<String> raw) {
        this.raw = List.copyOf(raw);
        for (int i = 0; i < raw.size(); i++) {
            String name = raw.get(i);
            if (!name.startsWith("--") || name.length() < 3) {
                throw new IllegalArgumentException("Unexpected argument '%s'".formatted(name));
            }
            if (i + 1 >= raw.size()) {
                throw new IllegalArgumentException("Missing value of option '%s'".formatted(name));
            }
            i++;
            values.put(name.substring(2), raw.get(i));
        }
    }

    List<String> raw() {
        return raw;
    }

    Optional<String> find(String name) {
        return Optional.ofNullable(values.get(name));
    }

    String get(String name) {
        return find(name).orElseThrow(() -> new IllegalArgumentException("Missing option '--%s'".formatted(name)));
    }

    String get(String name, String defaultValue) {
        return find(name).orElse(defaultValue);
    }

    long getLong(String name) {
        return parseLong(name, get(name));
    }

    long getLong(String name, long defaultValue) {
        return find(name).map(it -> parseLong(name, it)).orElse(defaultValue);
    }

    int getInt(String name, int defaultValue) {
        return Math.toIntExact(getLong(name, defaultValue));
    }

    private static long parseLong(String name, String value) {
        try {
            return Long.parseLong(value.replace("_", ""));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("Option '--%s' must be a number, got '%s'".formatted(name, value), e);
        }
    }
}
