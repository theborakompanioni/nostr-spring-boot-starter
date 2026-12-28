package org.tbk.nostr.store.postgres;

import org.tbk.nostr.store.DefaultEventStore;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.spi.ConnectionSource;

/**
 * A store on Postgres, with live delivery across processes.
 */
public final class PostgresEventStore extends DefaultEventStore {
    private final PostgresLiveDelivery liveDelivery;
    private final PostgresNotifier notifier;

    PostgresEventStore(PostgresDialect dialect, ConnectionSource connections, StoreConfig config,
                       PostgresNotifier notifier, PostgresLiveDeliveryFactory liveDeliveryFactory) {
        super(dialect, connections, config);
        this.notifier = notifier;
        this.liveDelivery = liveDeliveryFactory == null ? null : liveDeliveryFactory.create(this::publishRemote);
        if (liveDelivery != null) {
            addListener((event, local) -> {
                if (local && event.seq() >= 0) {
                    liveDelivery.markLocal(event.seq());
                    notifier.stored(event.seq());
                }
            });
            liveDelivery.start();
        }
    }

    @FunctionalInterface
    interface PostgresLiveDeliveryFactory {
        PostgresLiveDelivery create(java.util.function.Consumer<org.tbk.nostr.store.StoredEvent> consumer);
    }

    /**
     * The listener receiving events of other processes, {@code null} if live delivery is off.
     */
    public PostgresLiveDelivery liveDelivery() {
        return liveDelivery;
    }

    @Override
    public void close() {
        if (liveDelivery != null) {
            liveDelivery.close();
        }
        if (notifier != null) {
            notifier.close();
        }
        super.close();
    }
}
