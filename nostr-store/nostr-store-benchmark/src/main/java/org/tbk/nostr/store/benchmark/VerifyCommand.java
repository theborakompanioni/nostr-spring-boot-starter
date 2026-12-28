package org.tbk.nostr.store.benchmark;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * {@code verify}: sends the requests of every query class to two relays and compares the events they return.
 */
final class VerifyCommand {

    private static final int VARIATIONS = 3;

    private static final int LISTED_IDS = 20;

    private VerifyCommand() {
        throw new UnsupportedOperationException();
    }

    static void run(Args args) throws IOException, InterruptedException {
        URI relayA = URI.create(args.get("relay-a"));
        URI relayB = URI.create(args.get("relay-b"));
        List<QueryClasses.QueryClass> classes = QueryClasses.of(QueryClasses.readManifest(args.get("manifest")));
        long timeoutNanos = TimeUnit.SECONDS.toNanos(args.getLong("request-timeout-seconds", 300));
        String reportFile = args.get("report");
        Map<String, Object> report = Reports.begin("verify", args);
        String runId = Long.toString(System.currentTimeMillis(), 36);

        int different = 0;
        List<Map<String, Object>> classReports = new ArrayList<>();
        try (HttpClient client = HttpClient.newHttpClient();
             RelaySession a = new RelaySession(client, relayA, timeoutNanos);
             RelaySession b = new RelaySession(client, relayB, timeoutNanos)) {
            for (QueryClasses.QueryClass queryClass : classes) {
                boolean identical = true;
                List<Map<String, Object>> variations = new ArrayList<>();
                for (int i = 0; i < Math.min(VARIATIONS, queryClass.filters().size()); i++) {
                    String subscriptionId = "v" + runId + "-" + classReports.size() + "-" + i;
                    RelaySession.QueryResult resultA = a.query(subscriptionId, queryClass.filters().get(i), true);
                    RelaySession.QueryResult resultB = b.query(subscriptionId, queryClass.filters().get(i), true);
                    Map<String, Object> variation = compare(resultA, resultB);
                    variation.put("variation", i);
                    identical &= Boolean.TRUE.equals(variation.get("identical"));
                    variations.add(variation);
                }
                Map<String, Object> classReport = new LinkedHashMap<>();
                classReport.put("name", queryClass.name());
                classReport.put("identical", identical);
                classReport.put("variations", variations);
                classReports.add(classReport);
                different += identical ? 0 : 1;
                Console.info("%-24s %s  (events: %s)", queryClass.name(), identical ? "identical" : "DIFFERENT",
                        variations.stream().map(it -> it.get("countA") + "/" + it.get("countB")).toList());
            }
        }
        report.put("relayA", relayA.toString());
        report.put("relayB", relayB.toString());
        report.put("classesCompared", classReports.size());
        report.put("classesDifferent", different);
        report.put("classes", classReports);
        Console.info("%d of %d query classes differ", different, classReports.size());
        Reports.finish(report, reportFile);
    }

    private static Map<String, Object> compare(RelaySession.QueryResult a, RelaySession.QueryResult b) {
        Set<String> onlyInA = new LinkedHashSet<>(a.ids());
        b.ids().forEach(onlyInA::remove);
        Set<String> onlyInB = new LinkedHashSet<>(b.ids());
        a.ids().forEach(onlyInB::remove);
        boolean sameSet = onlyInA.isEmpty() && onlyInB.isEmpty() && a.ids().size() == b.ids().size();
        boolean sameOrder = a.ids().equals(b.ids());
        boolean sameOutcome = Objects.equals(a.closed(), b.closed()) && a.failure() == null && b.failure() == null;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("identical", sameSet && sameOrder && sameOutcome);
        result.put("countA", a.ids().size());
        result.put("countB", b.ids().size());
        result.put("sameSet", sameSet);
        result.put("sameOrder", sameOrder);
        result.put("onlyInACount", onlyInA.size());
        result.put("onlyInBCount", onlyInB.size());
        result.put("onlyInA", onlyInA.stream().limit(LISTED_IDS).toList());
        result.put("onlyInB", onlyInB.stream().limit(LISTED_IDS).toList());
        result.put("answerA", answer(a));
        result.put("answerB", answer(b));
        return result;
    }

    private static String answer(RelaySession.QueryResult result) {
        if (result.failure() != null) {
            return "no answer: " + result.failure();
        }
        return result.closed() != null ? "CLOSED: " + result.closed() : "EOSE";
    }
}
