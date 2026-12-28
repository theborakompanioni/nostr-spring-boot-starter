package org.tbk.nostr.store.benchmark;

import org.HdrHistogram.Histogram;
import tools.jackson.jr.ob.JSON;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Builds and writes the JSON reports of the sub-commands.
 */
final class Reports {

    /** Latencies are recorded in microseconds, up to one hour. */
    private static final long HIGHEST_TRACKABLE_MICROS = 3_600_000_000L;

    private static final JSON PRETTY = JSON.std.with(JSON.Feature.PRETTY_PRINT_OUTPUT);

    private Reports() {
        throw new UnsupportedOperationException();
    }

    /**
     * Starts a report with the command, its arguments, the start time and the JVM version.
     */
    static Map<String, Object> begin(String command, Args args) {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("command", command);
        report.put("args", args.raw());
        report.put("startedAt", Instant.now().toString());
        report.put("jvm", System.getProperty("java.vm.name") + " " + Runtime.version());
        report.put("os", System.getProperty("os.name") + " " + System.getProperty("os.version") + " " + System.getProperty("os.arch"));
        report.put("processors", Runtime.getRuntime().availableProcessors());
        return report;
    }

    /**
     * Adds the end time and writes the report to {@code file}.
     */
    static void finish(Map<String, Object> report, String file) throws IOException {
        report.put("endedAt", Instant.now().toString());
        Path path = Path.of(file).toAbsolutePath();
        Path directory = path.getParent();
        if (directory != null) {
            Files.createDirectories(directory);
        }
        Files.writeString(path, PRETTY.asString(report) + "\n", StandardCharsets.UTF_8);
        Console.info("report written to %s", path);
    }

    static Histogram newHistogram() {
        return new Histogram(HIGHEST_TRACKABLE_MICROS, 3);
    }

    static void record(Histogram histogram, long nanos) {
        histogram.recordValue(Math.min(HIGHEST_TRACKABLE_MICROS, Math.max(0, nanos / 1_000)));
    }

    /**
     * Summarises a histogram of microseconds.
     */
    static Map<String, Object> summary(Histogram histogram) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("unit", "microseconds");
        summary.put("count", histogram.getTotalCount());
        summary.put("p50", histogram.getValueAtPercentile(50));
        summary.put("p95", histogram.getValueAtPercentile(95));
        summary.put("p99", histogram.getValueAtPercentile(99));
        summary.put("max", histogram.getMaxValue());
        summary.put("mean", Math.round(histogram.getMean() * 10) / 10.0);
        return summary;
    }
}
