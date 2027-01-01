package org.tbk.nostr.relay.store;

import org.tbk.nostr.base.Kinds;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.relay.support.SimpleEventStreamSupport;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.StoredEvent;

import java.util.function.Consumer;

import static java.util.Objects.requireNonNull;

/**
 * Passes events on to subscribers.
 * <ul>
 *     <li>events received from clients, after all interceptors have seen them</li>
 *     <li>events the application stored, after the commit</li>
 *     <li>events other processes stored in the same database (postgres)</li>
 * </ul>
 *
 * <p>Needs {@link StoreNostrSupport} to tell them apart.
 */
public class StoreEventStreamSupport extends SimpleEventStreamSupport {

    private final EventStore store;

    public StoreEventStreamSupport(EventStore store) {
        this.store = requireNonNull(store);
    }

    @Override
    public void init(Consumer<Event> eventConsumer) {
        super.init(eventConsumer);
        store.addListener((event, local) -> {
            if (isServed(event) && !(local && StoreNostrSupport.isReceiving(event))) {
                eventConsumer.accept(event.toEvent());
            }
        });
    }

    private static boolean isServed(StoredEvent event) {
        return event.kind() != Kinds.kindRequestToVanish.getValue()
               && event.kind() != Kinds.kindClientAuthentication.getValue();
    }
}
