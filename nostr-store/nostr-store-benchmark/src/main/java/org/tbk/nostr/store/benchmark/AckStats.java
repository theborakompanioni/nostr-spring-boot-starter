package org.tbk.nostr.store.benchmark;

import org.HdrHistogram.Histogram;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Counts the answers to published events and records the time until they arrived. Not thread-safe.
 */
final class AckStats {

    private static final int PREFIX_LENGTH = 60;

    private final Histogram latency = Reports.newHistogram();

    private final Map<String, Long> rejectedByPrefix = new TreeMap<>();

    private final Map<String, Long> notices = new TreeMap<>();

    private long accepted;

    private long duplicates;

    private long rejected;

    private long unanswered;

    /**
     * Records an {@code OK} message: {@code ["OK", <event id>, <true|false>, <message>]}.
     */
    void record(List<Object> ok, long nanos) {
        Reports.record(latency, nanos);
        String message = ok.size() > 3 && ok.get(3) != null ? String.valueOf(ok.get(3)) : "";
        if (ok.size() > 2 && Boolean.TRUE.equals(ok.get(2))) {
            accepted++;
            if (message.startsWith("duplicate:")) {
                duplicates++;
            }
        } else {
            rejected++;
            rejectedByPrefix.merge(message.length() > PREFIX_LENGTH ? message.substring(0, PREFIX_LENGTH) : message, 1L, Long::sum);
        }
    }

    /**
     * Records an event that got no answer: the relay did not respond in time or the connection was lost.
     */
    void recordUnanswered() {
        unanswered++;
    }

    /**
     * Records a {@code NOTICE} that arrived while waiting for an {@code OK}.
     */
    void recordNotice(String message) {
        notices.merge(message.length() > PREFIX_LENGTH ? message.substring(0, PREFIX_LENGTH) : message, 1L, Long::sum);
    }

    long answered() {
        return accepted + rejected;
    }

    void add(AckStats other) {
        latency.add(other.latency);
        accepted += other.accepted;
        duplicates += other.duplicates;
        rejected += other.rejected;
        unanswered += other.unanswered;
        other.rejectedByPrefix.forEach((prefix, count) -> rejectedByPrefix.merge(prefix, count, Long::sum));
        other.notices.forEach((prefix, count) -> notices.merge(prefix, count, Long::sum));
    }

    Map<String, Object> toReport() {
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("okTrue", accepted);
        report.put("okTrueDuplicate", duplicates);
        report.put("okFalse", rejected);
        report.put("okFalseByMessagePrefix", new LinkedHashMap<>(rejectedByPrefix));
        report.put("unanswered", unanswered);
        report.put("noticesByMessagePrefix", new LinkedHashMap<>(notices));
        report.put("latency", Reports.summary(latency));
        return report;
    }
}
