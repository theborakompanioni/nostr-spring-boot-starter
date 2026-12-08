package org.tbk.nostr.example.relay.impl.purge;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.example.relay.domain.event.EventEntityService;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

class EventPurgeJobTest {

    private static final Instant NOW = Instant.parse("2026-01-02T03:04:05Z");

    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void itShouldPurgeWithCutoffBasedOnRetention() {
        EventEntityService service = mock(EventEntityService.class);
        when(service.purge(any(), any(), anyInt())).thenReturn(3);

        long purged = new EventPurgeJob(service, Duration.ofHours(1), 10, CLOCK).purge();

        assertThat(purged, is(3L));
        Instant cutoff = NOW.minus(Duration.ofHours(1));
        verify(service, times(1)).purge(cutoff, cutoff, 10);
    }

    @Test
    void itShouldRunBatchesUntilBatchIsNotFull() {
        EventEntityService service = mock(EventEntityService.class);
        when(service.purge(any(), any(), anyInt())).thenReturn(10, 10, 4);

        long purged = new EventPurgeJob(service, Duration.ZERO, 10, CLOCK).purge();

        assertThat(purged, is(24L));
        verify(service, times(3)).purge(NOW, NOW, 10);
    }

    @Test
    void itShouldStopWhenNothingIsPurged() {
        EventEntityService service = mock(EventEntityService.class);
        when(service.purge(any(), any(), anyInt())).thenReturn(0);

        assertThat(new EventPurgeJob(service, Duration.ZERO, 10, CLOCK).purge(), is(0L));
        verify(service, times(1)).purge(any(), any(), anyInt());
    }

    @Test
    void itShouldNotPropagateErrorsWhenRunAsScheduledTask() {
        EventEntityService service = mock(EventEntityService.class);
        when(service.purge(any(), any(), anyInt())).thenThrow(new IllegalStateException("test"));

        // must not throw: an exception would cancel subsequent executions of the scheduled task
        new EventPurgeJob(service, Duration.ZERO, 10, CLOCK).run();

        verify(service, times(1)).purge(any(), any(), anyInt());
    }

    @Test
    void itShouldRejectInvalidBatchSize() {
        EventEntityService service = mock(EventEntityService.class);
        assertThrows(IllegalArgumentException.class, () -> new EventPurgeJob(service, Duration.ZERO, 0, CLOCK));
    }
}
