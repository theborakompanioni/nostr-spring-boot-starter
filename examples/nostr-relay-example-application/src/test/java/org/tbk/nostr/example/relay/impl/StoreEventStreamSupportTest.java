package org.tbk.nostr.example.relay.impl;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.store.DefaultEventStore;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.sqlite.SqliteEventStores;
import org.tbk.nostr.util.MoreEvents;

import java.util.ArrayList;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;

class StoreEventStreamSupportTest {

    @Test
    void itShouldPassOnEventsStoredByOtherRelaysOnly() {
        try (DefaultEventStore store = SqliteEventStores.open("jdbc:sqlite::memory:", StoreConfig.defaults())) {
            List<Event> passedOn = new ArrayList<>();
            new StoreEventStreamSupport(store).init(passedOn::add);
            Signer signer = SimpleSigner.random();
            Event event = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM"));

            // stored by this relay: its subscribers have it already
            assertThat(store.ingest(event).isStored(), is(true));
            assertThat(passedOn, is(empty()));

            store.publishRemote(store.query(Filter.newBuilder().build()).getFirst());
            assertThat(passedOn, contains(event));
        }
    }
}
