package org.tbk.nostr.relay.plugin.ratelimit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;

@ExtendWith(OutputCaptureExtension.class)
class RefusalLogTest {

    private final AtomicLong now = new AtomicLong(1_000);

    private RefusalLog log;

    @BeforeEach
    void setUp() {
        log = new RefusalLog("events-per-ip", now::get);
    }

    private static long lines(CapturedOutput output) {
        return output.getAll().lines().filter(it -> it.contains("events-per-ip")).count();
    }

    @Test
    void itShouldLogTheFirstRefusalAtOnce(CapturedOutput output) {
        log.refused();

        assertThat(lines(output), is(1L));
        assertThat(output.getAll(), containsString("refused 1 "));
    }

    @Test
    void itShouldLogAtMostOnceAMinute(CapturedOutput output) {
        for (int i = 0; i < 5; i++) {
            log.refused();
        }
        assertThat(lines(output), is(1L));

        now.addAndGet(Duration.ofMinutes(1).toNanos());
        log.refused();

        assertThat(lines(output), is(2L));
        assertThat(output.getAll(), containsString("refused 5 "));
    }

    // the clock may have any value, and wrap
    @ParameterizedTest
    @ValueSource(longs = {Long.MIN_VALUE, Long.MAX_VALUE, -60_000_000_000L})
    void itShouldWorkWithAnyClock(long start, CapturedOutput output) {
        now.set(start);
        log = new RefusalLog("events-per-ip", now::get);

        log.refused();
        log.refused();
        assertThat(lines(output), is(1L));

        now.addAndGet(Duration.ofMinutes(1).toNanos());
        log.refused();
        assertThat(lines(output), is(2L));
    }
}
