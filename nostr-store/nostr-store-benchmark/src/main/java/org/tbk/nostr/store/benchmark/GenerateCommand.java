package org.tbk.nostr.store.benchmark;

import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * {@code generate --events N --seed S --out FILE [--threads T]}: writes a data set and its manifest.
 */
final class GenerateCommand {

    private GenerateCommand() {
        throw new UnsupportedOperationException();
    }

    static void run(Args args) throws IOException {
        long events = args.getLong("events");
        long seed = args.getLong("seed");
        int threads = args.getInt("threads", Runtime.getRuntime().availableProcessors());
        Path file = Path.of(args.get("out")).toAbsolutePath();
        Path manifestFile = Path.of(file + ".manifest.json");
        Path directory = file.getParent();
        if (directory != null) {
            Files.createDirectories(directory);
        }

        Map<String, Object> report = Reports.begin("generate", args);
        long start = System.nanoTime();
        long[] last = {start, 0};
        Map<String, Object> manifest;
        try (OutputStream out = new BufferedOutputStream(Files.newOutputStream(file), 1 << 20)) {
            manifest = EventGenerator.generate(events, seed, threads, out, written -> {
                long now = System.nanoTime();
                if (now - last[0] >= 10_000_000_000L) {
                    Console.info("generated %,d of %,d events (%,.0f events/s)", written, events, (written - last[1]) / ((now - last[0]) / 1e9));
                    last[0] = now;
                    last[1] = written;
                }
            });
        }
        double seconds = (System.nanoTime() - start) / 1e9;
        manifest.put("file", file.toString());
        manifest.put("generation", report);
        report.put("seconds", seconds);
        report.put("eventsPerSecond", Math.round(events / seconds));
        Console.info("generated %,d events (%,d bytes) in %.1f s: %,.0f events/s (including key derivation)", events, Files.size(file), seconds, events / seconds);
        Reports.finish(manifest, manifestFile.toString());
    }
}
