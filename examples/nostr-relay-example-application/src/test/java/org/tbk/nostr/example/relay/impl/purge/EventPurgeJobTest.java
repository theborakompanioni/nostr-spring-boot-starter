package org.tbk.nostr.example.relay.impl.purge;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.store.EventStore;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.*;

class EventPurgeJobTest {
    private static final Instant NOW = Instant.parse("2026-01-02T03:04:05Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);

    @Test
    void itShouldPurgeWithCutoffBasedOnRetention() {
        EventStore store = mock(EventStore.class);
        when(store.purgeExpired(anyLong(), anyInt())).thenReturn(3);

        long purged = new EventPurgeJob(store, Duration.ofHours(1), 10, CLOCK).purge();

        assertThat(purged, is(3L));
        verify(store, times(1)).purgeExpired(NOW.minus(Duration.ofHours(1)).getEpochSecond(), 10);
    }

    @Test
    void itShouldRunBatchesUntilBatchIsNotFull() {
        EventStore store = mock(EventStore.class);
        when(store.purgeExpired(anyLong(), anyInt())).thenReturn(10, 10, 4);

        long purged = new EventPurgeJob(store, Duration.ZERO, 10, CLOCK).purge();

        assertThat(purged, is(24L));
        verify(store, times(3)).purgeExpired(NOW.getEpochSecond(), 10);
    }

    @Test
    void itShouldStopWhenNothingIsPurged() {
        EventStore store = mock(EventStore.class);
        when(store.purgeExpired(anyLong(), anyInt())).thenReturn(0);

        assertThat(new EventPurgeJob(store, Duration.ZERO, 10, CLOCK).purge(), is(0L));
        verify(store, times(1)).purgeExpired(anyLong(), anyInt());
    }

    @Test
    void itShouldNotPropagateErrorsWhenRunAsScheduledTask() {
        EventStore store = mock(EventStore.class);
        when(store.purgeExpired(anyLong(), anyInt())).thenThrow(new IllegalStateException("test"));

        // must not throw: an exception would cancel subsequent executions of the scheduled task
        new EventPurgeJob(store, Duration.ZERO, 10, CLOCK).run();

        verify(store, times(1)).purgeExpired(anyLong(), anyInt());
    }

    @Test
    void itShouldRejectInvalidBatchSize() {
        EventStore store = mock(EventStore.class);
        assertThrows(IllegalArgumentException.class, () -> new EventPurgeJob(store, Duration.ZERO, 0, CLOCK));
    }
}
