package org.tbk.nostr.store;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The core must stay usable where JDBC and Spring are missing (Android).
 */
class CoreDependenciesTest {
    private static final List<String> FORBIDDEN = List.of("java.sql.", "javax.sql.", "org.springframework.", "com.google.common.",
            "javax.naming.", "java.lang.management.", "java.awt.", "org.xerial.", "org.postgresql.", "com.zaxxer.");

    @Test
    void itShouldNotImportJdbcOrSpring() throws IOException {
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            List<Path> sources = files.filter(it -> it.toString().endsWith(".java")).toList();
            assertThat(sources).hasSizeGreaterThan(20);
            for (Path source : sources) {
                for (String line : Files.readAllLines(source)) {
                    if (line.startsWith("import ")) {
                        assertThat(FORBIDDEN).as("%s: %s", source, line).noneMatch(line::contains);
                    }
                }
            }
        }
    }
}
