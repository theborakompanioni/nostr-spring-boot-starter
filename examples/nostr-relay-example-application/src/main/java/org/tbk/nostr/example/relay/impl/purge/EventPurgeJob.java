package org.tbk.nostr.example.relay.impl.purge;

import lombok.extern.slf4j.Slf4j;
import org.tbk.nostr.example.relay.domain.event.EventEntityService;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import static java.util.Objects.requireNonNull;

/**
 * Purges events that have been deleted or expired longer than the retention period ago: their content, tags and
 * full-text search info are removed permanently, only a tombstone is kept (see {@link EventEntityService#purge}).
 * Runs in batches (each in its own transaction), so that the database is not locked for long periods of time.
 */
@Slf4j
public class EventPurgeJob implements Runnable {

    private final EventEntityService eventEntityService;

    private final Duration retention;

    private final int batchSize;

    private final Clock clock;

    public EventPurgeJob(EventEntityService eventEntityService, Duration retention, int batchSize, Clock clock) {
        if (batchSize <= 0) {
            throw new IllegalArgumentException("'batchSize' must be greater than zero");
        }
        this.eventEntityService = requireNonNull(eventEntityService);
        this.retention = requireNonNull(retention);
        this.batchSize = batchSize;
        this.clock = requireNonNull(clock);
    }

    @Override
    public void run() {
        try {
            long purged = purge();
            if (purged > 0) {
                log.info("Purged {} deleted or expired events.", purged);
            }
        } catch (Exception e) {
            log.warn("Error while purging deleted or expired events: {}", e.getMessage());
        }
    }

    /**
     * @return the number of purged events
     */
    public long purge() {
        Instant cutoff = clock.instant().minus(retention);

        long total = 0;
        int purged;
        do {
            purged = eventEntityService.purge(cutoff, cutoff, batchSize);
            total += purged;
        } while (purged >= batchSize);

        return total;
    }
}
