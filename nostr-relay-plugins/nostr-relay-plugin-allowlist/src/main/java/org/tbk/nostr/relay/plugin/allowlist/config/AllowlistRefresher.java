package org.tbk.nostr.relay.plugin.allowlist.config;

import org.tbk.nostr.relay.plugin.allowlist.jdbc.JdbcAllowlist;

import javax.annotation.Nullable;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Reloads the database allowlist periodically on a daemon thread.
 */
class AllowlistRefresher implements AutoCloseable {

    private final ScheduledExecutorService executor = Executors.newSingleThreadScheduledExecutor(runnable -> {
        Thread thread = new Thread(runnable, "nostr-allowlist-refresh");
        thread.setDaemon(true);
        return thread;
    });

    /**
     * @param allowlist {@code null} to do nothing (another allowlist is in use)
     */
    AllowlistRefresher(@Nullable JdbcAllowlist allowlist, Duration interval) {
        if (allowlist != null) {
            long millis = interval.toMillis();
            executor.scheduleWithFixedDelay(allowlist::reload, millis, millis, TimeUnit.MILLISECONDS);
        }
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
