package org.tbk.nostr.example.relay.impl.purge;

import lombok.extern.slf4j.Slf4j;
import org.tbk.nostr.store.EventStore;

import java.time.Clock;
import java.time.Duration;

import static java.util.Objects.requireNonNull;

/**
 * Deletes events that expired longer than the retention period ago (expired events are not served in the meantime).
 * Runs in batches, each in its own transaction, so that the database is not locked for long periods of time.
 *
 * <p>Deleted events need no purging: the store removes them when it stores the deletion request.
 */
@Slf4j
public class EventPurgeJob implements Runnable {

    private final EventStore store;
    private final Duration retention;
    private final int batchSize;
    private final Clock clock;

    public EventPurgeJob(EventStore store, Duration retention, int batchSize, Clock clock) {
        if (batchSize <= 0) {
            throw new IllegalArgumentException("'batchSize' must be greater than zero");
        }
        this.store = requireNonNull(store);
        this.retention = requireNonNull(retention);
        this.batchSize = batchSize;
        this.clock = requireNonNull(clock);
    }

    @Override
    public void run() {
        try {
            long purged = purge();
            if (purged > 0) {
                log.info("Purged {} expired events.", purged);
            }
        } catch (Exception e) {
            log.warn("Error while purging expired events: {}", e.getMessage());
        }
    }

    /**
     * @return the number of purged events
     */
    public long purge() {
        long cutoff = clock.instant().minus(retention).getEpochSecond();
        long total = 0;
        int purged;
        do {
            purged = store.purgeExpired(cutoff, batchSize);
            total += purged;
        } while (purged >= batchSize);
        return total;
    }
}
