package org.tbk.nostr.store.benchmark;

import org.HdrHistogram.Histogram;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;

/**
 * {@code query}: runs the query classes in a closed loop on several connections, optionally mixed with new events.
 */
final class QueryCommand {

    /**
     * The measurements of one query class. Not thread-safe.
     */
    private static final class ClassStats {

        private final Histogram eose = Reports.newHistogram();
        private final Histogram firstEvent = Reports.newHistogram();
        private final Map<String, Long> closed = new TreeMap<>();
        private final Map<String, Long> notices = new TreeMap<>();
        private final Map<String, Long> failures = new TreeMap<>();
        private long eventsMin = Long.MAX_VALUE;
        private long eventsMax;
        private long eventsTotal;

        void record(RelaySession.QueryResult result) {
            result.notices().forEach(it -> notices.merge(it, 1L, Long::sum));
            if (result.failure() != null) {
                failures.merge(result.failure(), 1L, Long::sum);
            } else if (result.closed() != null) {
                closed.merge(result.closed(), 1L, Long::sum);
            } else {
                Reports.record(eose, result.eoseNanos());
                if (result.firstEventNanos() >= 0) {
                    Reports.record(firstEvent, result.firstEventNanos());
                }
                eventsMin = Math.min(eventsMin, result.events());
                eventsMax = Math.max(eventsMax, result.events());
                eventsTotal += result.events();
            }
        }

        void add(ClassStats other) {
            eose.add(other.eose);
            firstEvent.add(other.firstEvent);
            other.closed.forEach((message, count) -> closed.merge(message, count, Long::sum));
            other.notices.forEach((message, count) -> notices.merge(message, count, Long::sum));
            other.failures.forEach((message, count) -> failures.merge(message, count, Long::sum));
            eventsMin = Math.min(eventsMin, other.eventsMin);
            eventsMax = Math.max(eventsMax, other.eventsMax);
            eventsTotal += other.eventsTotal;
        }

        Map<String, Object> toReport(QueryClasses.QueryClass queryClass) {
            long requests = eose.getTotalCount();
            Map<String, Object> events = new LinkedHashMap<>();
            events.put("min", requests == 0 ? 0 : eventsMin);
            events.put("avg", requests == 0 ? 0 : Math.round(eventsTotal * 10.0 / requests) / 10.0);
            events.put("max", eventsMax);
            Map<String, Object> report = new LinkedHashMap<>();
            report.put("name", queryClass.name());
            report.put("filterVariations", queryClass.filters().size());
            report.put("filterLength", queryClass.filters().get(0).length());
            report.put("requests", requests);
            report.put("timeToEose", Reports.summary(eose));
            report.put("timeToFirstEvent", Reports.summary(firstEvent));
            report.put("events", events);
            report.put("closed", new LinkedHashMap<>(closed));
            report.put("notices", new LinkedHashMap<>(notices));
            report.put("failures", new LinkedHashMap<>(failures));
            return report;
        }
    }

    /**
     * Hands out the lines of a data set, starting at a given line.
     */
    private static final class EventSource implements AutoCloseable {

        private final BufferedReader reader;

        private long nextLine;

        private boolean exhausted;

        EventSource(String file, long from) throws IOException {
            this.reader = Files.newBufferedReader(Path.of(file), StandardCharsets.UTF_8);
            this.nextLine = 1;
            String skipped = "";
            while (nextLine < from && skipped != null) {
                skipped = reader.readLine();
                nextLine += skipped == null ? 0 : 1;
            }
        }

        synchronized String next() throws IOException {
            String line = reader.readLine();
            if (line != null) {
                nextLine++;
            } else {
                exhausted = true;
            }
            return line;
        }

        synchronized long nextLine() {
            return nextLine;
        }

        /**
         * Tells whether the file ran out of events: from then on only requests were sent.
         */
        synchronized boolean exhausted() {
            return exhausted;
        }

        @Override
        public synchronized void close() throws IOException {
            reader.close();
        }
    }

    /**
     * The state of one connection.
     */
    private static final class Worker {

        private final List<ClassStats> stats = new ArrayList<>();
        private final AckStats acknowledgements = new AckStats();
        private long measuredNanos;
        private int reconnects;
    }

    private QueryCommand() {
        throw new UnsupportedOperationException();
    }

    static void run(Args args) throws IOException, InterruptedException {
        URI relay = URI.create(args.get("relay"));
        List<QueryClasses.QueryClass> classes = QueryClasses.of(QueryClasses.readManifest(args.get("manifest")));
        int connections = args.getInt("connections", 1);
        long durationNanos = TimeUnit.SECONDS.toNanos(args.getLong("duration-seconds", 60));
        long warmupNanos = TimeUnit.SECONDS.toNanos(args.getLong("warmup-seconds", 10));
        long timeoutNanos = TimeUnit.SECONDS.toNanos(args.getLong("request-timeout-seconds", 120));
        long seed = args.getLong("seed", 1);
        String mix = args.get("mix", "read-only");
        double eventShare = switch (mix) {
            case "read-only" -> 0;
            case "read-heavy" -> 0.05;
            case "backfill" -> 0.90;
            default -> throw new IllegalArgumentException("Unknown mix '%s'".formatted(mix));
        };
        String reportFile = args.get("report");
        Map<String, Object> report = Reports.begin("query", args);
        String runId = Long.toString(System.currentTimeMillis(), 36);

        HttpClient client = HttpClient.newHttpClient();
        List<Worker> workers = new ArrayList<>();
        List<Thread> threads = new ArrayList<>();
        LongAdder operations = new LongAdder();
        AtomicReference<Exception> failure = new AtomicReference<>();
        try (EventSource source = eventShare > 0 ? new EventSource(args.get("in"), args.getLong("from", 1)) : null) {
            long firstLine = source == null ? 0 : source.nextLine();
            long start = System.nanoTime();
            long measureFrom = start + warmupNanos;
            long end = measureFrom + durationNanos;
            for (int i = 0; i < connections; i++) {
                int index = i;
                Worker worker = new Worker();
                classes.forEach(it -> worker.stats.add(new ClassStats()));
                workers.add(worker);
                threads.add(Thread.ofPlatform().name("query-" + i).start(() -> {
                    try (RelaySession session = new RelaySession(client, relay, timeoutNanos)) {
                        loop(session, worker, classes, source, eventShare, new SplitMix(seed * 1_000_003 + index), runId + "-" + index,
                                index, measureFrom, end, operations);
                        worker.reconnects = session.reconnects();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        failure.compareAndSet(null, e);
                    } catch (IOException | RuntimeException e) {
                        failure.compareAndSet(null, e);
                    }
                }));
            }
            long previous = 0;
            for (Thread thread : threads) {
                while (!thread.join(Duration.ofSeconds(10))) {
                    long total = operations.sum();
                    String phase = System.nanoTime() < measureFrom ? "warm-up" : "measuring";
                    Console.info("%s: %,d requests and events answered (%,.0f /s)", phase, total, (total - previous) / 10.0);
                    previous = total;
                }
            }
            report.put("relay", relay.toString());
            report.put("mix", mix);
            report.put("connections", connections);
            report.put("warmupSeconds", warmupNanos / 1e9);
            report.put("failure", failure.get() == null ? null : failure.get().toString());
            report.put("reconnects", workers.stream().mapToInt(it -> it.reconnects).sum());

            // every connection measures from the end of the warm-up to the end of its last operation
            double seconds = workers.stream().mapToLong(it -> it.measuredNanos).average().orElse(0) / 1e9;
            report.put("measuredSeconds", seconds);
            long requests = 0;
            List<Map<String, Object>> classReports = new ArrayList<>();
            for (int i = 0; i < classes.size(); i++) {
                ClassStats total = new ClassStats();
                for (Worker worker : workers) {
                    total.add(worker.stats.get(i));
                }
                requests += total.eose.getTotalCount();
                classReports.add(total.toReport(classes.get(i)));
                Map<String, Object> eose = Reports.summary(total.eose);
                Console.info("%-24s requests %,7d  p50 %,9d us  p95 %,9d us  p99 %,9d us  max %,9d us  events avg %s  closed %d  failures %d",
                        classes.get(i).name(), eose.get("count"), eose.get("p50"), eose.get("p95"), eose.get("p99"), eose.get("max"),
                        ((Map<?, ?>) classReports.get(i).get("events")).get("avg"), total.closed.values().stream().mapToLong(Long::longValue).sum(),
                        total.failures.values().stream().mapToLong(Long::longValue).sum());
            }
            report.put("requests", requests);
            report.put("requestsPerSecond", seconds == 0 ? 0 : Math.round(requests / seconds * 10) / 10.0);
            if (source != null) {
                AckStats acknowledgements = new AckStats();
                workers.forEach(it -> acknowledgements.add(it.acknowledgements));
                Map<String, Object> ingest = new LinkedHashMap<>();
                ingest.put("firstLine", firstLine);
                ingest.put("nextLine", source.nextLine());
                ingest.put("exhausted", source.exhausted());
                ingest.put("eventsAnswered", acknowledgements.answered());
                ingest.put("eventsPerSecond", seconds == 0 ? 0 : Math.round(acknowledgements.answered() / seconds * 10) / 10.0);
                ingest.put("acknowledgements", acknowledgements.toReport());
                report.put("ingest", ingest);
                Console.info("ingest (measured part): %s", ingest);
            }
            report.put("classes", classReports);
        } finally {
            client.close();
        }
        Reports.finish(report, reportFile);
        if (failure.get() != null) {
            throw new IOException("Query run failed", failure.get());
        }
    }

    private static void loop(RelaySession session, Worker worker, List<QueryClasses.QueryClass> classes, EventSource source, double eventShare,
                             SplitMix random, String idPrefix, int index, long measureFrom, long end, LongAdder operations)
            throws IOException, InterruptedException {
        session.connect();
        AckStats warmupAcknowledgements = new AckStats();
        long requests = 0;
        long now = System.nanoTime();
        while (now < end) {
            boolean measured = now >= measureFrom;
            String event = source != null && random.nextDouble() < eventShare ? source.next() : null;
            if (event != null) {
                session.publish(event, measured ? worker.acknowledgements : warmupAcknowledgements);
            } else {
                // classes take turns; each connection starts with another class and another variation of its filter
                int classIndex = (int) ((index + requests) % classes.size());
                List<String> filters = classes.get(classIndex).filters();
                String filter = filters.get((int) ((index * 7L + requests / classes.size()) % filters.size()));
                RelaySession.QueryResult result = session.query(idPrefix + "-" + requests, filter, false);
                if (measured) {
                    worker.stats.get(classIndex).record(result);
                }
                requests++;
            }
            operations.increment();
            now = System.nanoTime();
            if (measured) {
                worker.measuredNanos = now - measureFrom;
            }
        }
    }
}
