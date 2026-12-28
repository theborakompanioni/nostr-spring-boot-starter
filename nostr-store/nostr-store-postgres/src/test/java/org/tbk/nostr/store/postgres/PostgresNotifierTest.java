package org.tbk.nostr.store.postgres;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;

class PostgresNotifierTest {
    private static final String PREFIX = "instance:";

    private static List<String> payloads(List<Long> seqs) {
        return PostgresNotifier.payloads("instance", seqs);
    }

    @Test
    void itShouldSendOnePayloadIfItFits() {
        assertThat(payloads(List.of(1L, 2L, 30L))).containsExactly("instance:1,2,30");
        assertThat(payloads(List.of())).isEmpty();
    }

    @Test
    void itShouldSplitPayloadsBelowTheLimitOfPostgres() {
        // 20 characters each: 40,000 in all
        List<Long> seqs = LongStream.range(0, 2_000).map(it -> Long.MAX_VALUE - it).boxed().toList();

        List<String> payloads = payloads(seqs);

        assertThat(payloads).hasSize(6).allSatisfy(it -> assertThat(it).startsWith(PREFIX).hasSizeLessThan(8_000));
        List<Long> sent = payloads.stream()
                .flatMap(it -> Arrays.stream(it.substring(PREFIX.length()).split(",")))
                .map(Long::valueOf)
                .toList();
        assertThat(sent).isEqualTo(seqs);
    }
}
