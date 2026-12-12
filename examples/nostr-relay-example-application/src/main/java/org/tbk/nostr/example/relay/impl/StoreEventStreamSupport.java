package org.tbk.nostr.example.relay.impl;

import org.tbk.nostr.proto.Event;
import org.tbk.nostr.relay.support.SimpleEventStreamSupport;
import org.tbk.nostr.store.EventStore;

import java.util.function.Consumer;

import static java.util.Objects.requireNonNull;

/**
 * Passes on the events handled by this relay, and the events other relays stored in the same database (postgres).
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
            if (!local) {
                eventConsumer.accept(event.toEvent());
            }
        });
    }
}
