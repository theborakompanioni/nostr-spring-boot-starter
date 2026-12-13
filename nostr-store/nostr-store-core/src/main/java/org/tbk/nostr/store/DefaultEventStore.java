package org.tbk.nostr.store;

import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.store.internal.BackgroundWorker;
import org.tbk.nostr.store.spi.ConnectionSource;
import org.tbk.nostr.store.spi.StoreDialect;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

/**
 * An {@link EventStore} on any engine, given its dialect and connections.
 */
public class DefaultEventStore implements EventStore {
    private final org.tbk.nostr.store.internal.StoreOperations operations;
    private final ConnectionSource connections;
    private final BackgroundWorker vanishWorker;

    public DefaultEventStore(StoreDialect dialect, ConnectionSource connections, StoreConfig config) {
        this.connections = connections;
        this.operations = new org.tbk.nostr.store.internal.StoreOperations(dialect, connections, config);
        if (config.vanishEnabled()) {
            // finishes large requests to vanish, also those another process or a crash left behind
            BackgroundWorker[] worker = new BackgroundWorker[1];
            worker[0] = new BackgroundWorker("nostr-store-vanish", config.vanishCheckIntervalMs(),
                    () -> operations.continuePendingVanishes(() -> worker[0].isClosed()));
            this.vanishWorker = worker[0];
            operations.onVanishPending(vanishWorker::wake);
            vanishWorker.start();
        } else {
            this.vanishWorker = null;
        }
    }

    @Override
    public IngestResult ingest(Event event) {
        return operations.ingestAll(List.of(event), null).getFirst();
    }

    @Override
    public IngestResult ingest(Event event, String relayUrl) {
        return operations.ingestAll(List.of(event), relayUrl).getFirst();
    }

    @Override
    public List<IngestResult> ingestAll(List<Event> events) {
        return operations.ingestAll(events, null);
    }

    @Override
    public List<IngestResult> ingestAll(List<Event> events, String relayUrl) {
        return operations.ingestAll(events, relayUrl);
    }

    @Override
    public List<StoredEvent> query(Collection<Filter> filters) {
        return operations.query(filters);
    }

    @Override
    public CountResult count(Collection<Filter> filters) {
        return operations.count(filters);
    }

    @Override
    public Optional<StoredEvent> findById(byte[] id) {
        return operations.findById(id);
    }

    @Override
    public boolean isDeleted(Event event) {
        return operations.isDeleted(event);
    }

    @Override
    public int deleteByIds(Collection<byte[]> ids) {
        return operations.deleteByIds(ids);
    }

    @Override
    public List<String> findRelays(byte[] id) {
        return operations.findRelays(id);
    }

    @Override
    public int purgeExpired(int limit) {
        return operations.purgeExpired(limit);
    }

    @Override
    public int purgeExpired(long expiredBefore, int limit) {
        return operations.purgeExpired(expiredBefore, limit);
    }

    @Override
    public Optional<StoredEvent> findByAddress(byte[] pubkey, int kind, String identifier) {
        return operations.findByAddress(pubkey, kind, identifier);
    }

    @Override
    public int deleteCreatedBefore(long createdAt, int limit) {
        return operations.deleteCreatedBefore(createdAt, limit);
    }

    @Override
    public int removeOrphanTagRows(int limit) {
        return operations.removeOrphanTagRows(limit);
    }

    @Override
    public long rebuildTagIndex() {
        return operations.rebuildTagIndex();
    }

    @Override
    public void addListener(StoreListener listener) {
        operations.addListener(listener);
    }

    @Override
    public void removeListener(StoreListener listener) {
        operations.removeListener(listener);
    }

    /**
     * Passes an event stored by another process on to the listeners.
     */
    public void publishRemote(StoredEvent event) {
        operations.publish(event, false);
    }

    @Override
    public void close() {
        if (vanishWorker != null) {
            vanishWorker.close();
        }
        connections.close();
    }
}
