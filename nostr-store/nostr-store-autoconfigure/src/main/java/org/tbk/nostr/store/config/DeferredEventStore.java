package org.tbk.nostr.store.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.store.CountResult;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.IngestResult;
import org.tbk.nostr.store.StoreException;
import org.tbk.nostr.store.StoreListener;
import org.tbk.nostr.store.StoredEvent;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;

/**
 * Stands in for a store that could not be opened: fails every call with the reason, until the store can be opened.
 */
final class DeferredEventStore implements EventStore {
    private static final Logger log = LoggerFactory.getLogger(DeferredEventStore.class);

    // every minute, by default
    private static final int LOG_INTERVAL = 6;

    private final Object lock = new Object();
    private final boolean appliesVanish;
    private final List<StoreListener> listeners = new ArrayList<>();
    private final Thread thread;
    private volatile String reason;
    private volatile EventStore store;
    private volatile boolean closed;

    private DeferredEventStore(String reason, boolean appliesVanish, Callable<EventStore> opener, Duration retryInterval) {
        this.reason = reason;
        this.appliesVanish = appliesVanish;
        this.thread = opener == null ? null : Thread.ofPlatform().daemon().name("nostr-store-open").unstarted(() -> run(opener, retryInterval));
    }

    /**
     * @param reason what is wrong, and what to do
     */
    static DeferredEventStore unavailable(String reason, boolean appliesVanish) {
        return new DeferredEventStore(reason, appliesVanish, null, null);
    }

    /**
     * @param opener tried again until it returns a store, or throws a {@link StoreSetupException}
     */
    static DeferredEventStore retrying(String reason, boolean appliesVanish, Callable<EventStore> opener, Duration interval) {
        DeferredEventStore deferred = new DeferredEventStore(reason, appliesVanish, opener, interval);
        deferred.thread.start();
        return deferred;
    }

    private void run(Callable<EventStore> opener, Duration interval) {
        for (int attempt = 1; !closed; attempt++) {
            try {
                Thread.sleep(interval);
                if (opened(opener.call())) {
                    log.info("The nostr store is available now.");
                }
                return;
            } catch (InterruptedException e) {
                return;
            } catch (StoreSetupException e) {
                reason = e.getMessage();
                log.error("The nostr store is not available: {}", reason);
                return;
            } catch (Exception e) {
                reason = e.getMessage();
                // now and then: nobody may have seen the first one
                log.atLevel(attempt % LOG_INTERVAL == 0 ? Level.WARN : Level.DEBUG).log("The nostr store is still not available: {}", reason);
            }
        }
    }

    private boolean opened(EventStore opened) {
        synchronized (lock) {
            if (!closed) {
                listeners.forEach(opened::addListener);
                store = opened;
                return true;
            }
        }
        opened.close();
        return false;
    }

    private EventStore store() {
        EventStore opened = store;
        if (opened == null) {
            throw new StoreException("The nostr store is not available: " + reason);
        }
        return opened;
    }

    @Override
    public boolean appliesVanish() {
        return appliesVanish;
    }

    @Override
    public boolean isVanished(byte[] pubkey) {
        return store().isVanished(pubkey);
    }

    @Override
    public List<IngestResult> ingestAll(List<Event> events, String relayUrl) {
        return store().ingestAll(events, relayUrl);
    }

    @Override
    public List<StoredEvent> query(Collection<Filter> filters) {
        return store().query(filters);
    }

    @Override
    public CountResult count(Collection<Filter> filters) {
        return store().count(filters);
    }

    @Override
    public Optional<StoredEvent> findById(byte[] id) {
        return store().findById(id);
    }

    @Override
    public Optional<StoredEvent> findByAddress(byte[] pubkey, int kind, String identifier) {
        return store().findByAddress(pubkey, kind, identifier);
    }

    @Override
    public boolean isDeleted(Event event) {
        return store().isDeleted(event);
    }

    @Override
    public int deleteByIds(Collection<byte[]> ids) {
        return store().deleteByIds(ids);
    }

    @Override
    public List<String> findRelays(byte[] id) {
        return store().findRelays(id);
    }

    @Override
    public int purgeExpired(int limit) {
        return store().purgeExpired(limit);
    }

    @Override
    public int purgeExpired(long expiredBefore, int limit) {
        return store().purgeExpired(expiredBefore, limit);
    }

    @Override
    public int deleteCreatedBefore(long createdAt, int limit) {
        return store().deleteCreatedBefore(createdAt, limit);
    }

    @Override
    public void addListener(StoreListener listener) {
        synchronized (lock) {
            listeners.add(listener);
            if (store != null) {
                store.addListener(listener);
            }
        }
    }

    @Override
    public void removeListener(StoreListener listener) {
        synchronized (lock) {
            listeners.remove(listener);
            if (store != null) {
                store.removeListener(listener);
            }
        }
    }

    @Override
    public void close() {
        EventStore opened;
        synchronized (lock) {
            closed = true;
            opened = store;
        }
        if (thread != null) {
            thread.interrupt();
        }
        if (opened != null) {
            opened.close();
        }
    }
}
