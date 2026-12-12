package org.tbk.nostr.store.benchmark;

import java.io.BufferedReader;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.LongAdder;

/**
 * {@code load}: publishes the events of a data set over several connections, each waiting for {@code OK} before
 * sending its next event.
 *
 * <p>All events of an author go through the same connection in file order, as replaceable events and deletions
 * depend on that order.
 */
final class LoadCommand {

    private static final String PUBKEY_KEY = "\"pubkey\":\"";

    private static final String END = "";

    private static final int QUEUE_CAPACITY = 64;

    private LoadCommand() {
        throw new UnsupportedOperationException();
    }

    static void run(Args args) throws IOException, InterruptedException {
        URI relay = URI.create(args.get("relay"));
        Path file = Path.of(args.get("in"));
        long from = Math.max(1, args.getLong("from", 1));
        long to = args.getLong("to", Long.MAX_VALUE);
        int connections = args.getInt("connections", 8);
        long maxSeconds = args.getLong("max-seconds", 0);
        long timeoutNanos = TimeUnit.SECONDS.toNanos(args.getLong("ack-timeout-seconds", 120));
        Map<String, Object> report = Reports.begin("load", args);

        HttpClient client = HttpClient.newHttpClient();
        List<BlockingQueue<String>> queues = new ArrayList<>();
        List<AckStats> stats = new ArrayList<>();
        List<RelaySession> sessions = new ArrayList<>();
        List<Thread> workers = new ArrayList<>();
        LongAdder answered = new LongAdder();
        AtomicReference<Exception> failure = new AtomicReference<>();
        for (int i = 0; i < connections; i++) {
            BlockingQueue<String> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
            AckStats connectionStats = new AckStats();
            RelaySession session = new RelaySession(client, relay, timeoutNanos);
            session.connect();
            queues.add(queue);
            stats.add(connectionStats);
            sessions.add(session);
            workers.add(Thread.ofPlatform().name("load-" + i).unstarted(() -> publish(queue, session, connectionStats, answered, failure)));
        }

        long start = System.nanoTime();
        long deadline = maxSeconds > 0 ? start + TimeUnit.SECONDS.toNanos(maxSeconds) : Long.MAX_VALUE;
        List<Map<String, Object>> intervals = Collections.synchronizedList(new ArrayList<>());
        ScheduledExecutorService ticker = Executors.newSingleThreadScheduledExecutor(runnable -> Thread.ofPlatform().daemon().unstarted(runnable));
        long[] previous = {0, start};
        ticker.scheduleAtFixedRate(() -> {
            long now = System.nanoTime();
            long total = answered.sum();
            double rate = (total - previous[0]) / ((now - previous[1]) / 1e9);
            Map<String, Object> interval = new LinkedHashMap<>();
            interval.put("second", Math.round((now - start) / 1e9));
            interval.put("events", total);
            interval.put("eventsPerSecond", Math.round(rate));
            intervals.add(interval);
            Console.info("%,d events answered (%,.0f events/s)", total, rate);
            previous[0] = total;
            previous[1] = now;
        }, 10, 10, TimeUnit.SECONDS);

        workers.forEach(Thread::start);
        long lastLine = from - 1;
        boolean stopped = false;
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            long lineNumber = 0;
            String line = reader.readLine();
            while (line != null && lineNumber < to && !stopped) {
                lineNumber++;
                if (lineNumber >= from && !line.isEmpty()) {
                    BlockingQueue<String> queue = queues.get(connectionOf(line, connections));
                    boolean queued = false;
                    while (!queued && !stopped) {
                        queued = queue.offer(line, 100, TimeUnit.MILLISECONDS);
                        stopped = !queued && (System.nanoTime() >= deadline || failure.get() != null);
                    }
                    if (queued) {
                        lastLine = lineNumber;
                    }
                    stopped |= System.nanoTime() >= deadline || failure.get() != null;
                }
                line = reader.readLine();
            }
        } finally {
            // connections send what was handed to them, so that all lines up to 'lastLine' are sent
            for (BlockingQueue<String> queue : queues) {
                while (!queue.offer(END, 100, TimeUnit.MILLISECONDS)) {
                    if (failure.get() != null) {
                        queue.clear();
                    }
                }
            }
            for (Thread worker : workers) {
                worker.join();
            }
            ticker.shutdownNow();
            sessions.forEach(RelaySession::close);
            client.close();
        }
        double seconds = (System.nanoTime() - start) / 1e9;

        AckStats total = new AckStats();
        stats.forEach(total::add);
        report.put("relay", relay.toString());
        report.put("file", file.toAbsolutePath().toString());
        report.put("connections", connections);
        report.put("firstLine", from);
        report.put("lastLine", lastLine);
        report.put("nextLine", lastLine + 1);
        report.put("stoppedByMaxSeconds", stopped && failure.get() == null);
        report.put("failure", failure.get() == null ? null : failure.get().toString());
        report.put("seconds", seconds);
        report.put("eventsAnswered", total.answered());
        report.put("eventsPerSecond", Math.round(total.answered() / seconds * 10) / 10.0);
        report.put("reconnects", sessions.stream().mapToInt(RelaySession::reconnects).sum());
        report.put("acknowledgements", total.toReport());
        report.put("intervals", List.copyOf(intervals));
        Console.info("lines %,d to %,d: %,d events answered in %.1f s (%,.0f events/s)%s", from, lastLine, total.answered(), seconds,
                total.answered() / seconds, stopped ? ", stopped early" : "");
        Console.info("acknowledgements: %s", total.toReport());
        if (args.find("report").isPresent()) {
            Reports.finish(report, args.get("report"));
        }
        if (failure.get() != null) {
            throw new IOException("Load failed", failure.get());
        }
    }

    private static void publish(BlockingQueue<String> queue, RelaySession session, AckStats stats, LongAdder answered, AtomicReference<Exception> failure) {
        try {
            String line = queue.take();
            while (!END.equals(line)) {
                long before = stats.answered();
                session.publish(line, stats);
                answered.add(stats.answered() - before);
                line = queue.take();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            failure.compareAndSet(null, e);
        } catch (IOException | RuntimeException e) {
            failure.compareAndSet(null, e);
        }
    }

    /**
     * Assigns an event to a connection by the public key of its author.
     */
    static int connectionOf(String eventJson, int connections) {
        int start = eventJson.indexOf(PUBKEY_KEY) + PUBKEY_KEY.length();
        return (int) (Long.parseLong(eventJson, start, start + 15, 16) % connections);
    }
}
