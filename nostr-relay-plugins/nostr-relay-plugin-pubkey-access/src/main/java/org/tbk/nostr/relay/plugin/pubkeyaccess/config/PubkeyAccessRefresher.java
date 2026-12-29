package org.tbk.nostr.relay.plugin.pubkeyaccess.config;

import org.tbk.nostr.relay.plugin.pubkeyaccess.jdbc.JdbcPubkeyAccess;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Reads the table periodically on a daemon thread, for changes of other processes.
 */
class PubkeyAccessRefresher implements AutoCloseable {

    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "nostr-pubkey-access-refresh");
        thread.setDaemon(true);
        return thread;
    });

    PubkeyAccessRefresher(JdbcPubkeyAccess access, Duration interval) {
        long millis = interval.toMillis();
        executor.scheduleWithFixedDelay(access::reload, millis, millis, TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
