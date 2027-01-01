package org.tbk.nostr.relay.store;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
    private final Signer signer = SimpleSigner.random();
    private final List<Event> passedOn = new ArrayList<>();
    private DefaultEventStore store;

    @BeforeEach
    void setUp() {
        store = SqliteEventStores.open("jdbc:sqlite::memory:", StoreConfig.defaults());
        new StoreEventStreamSupport(store).init(passedOn::add);
    }

    @AfterEach
    void tearDown() {
        store.close();
    }

    private Event note(String content) {
        return MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), content));
    }

    @Test
    void itShouldPassOnEventsOfTheApplication() {
        Event event = note("GM");
        assertThat(store.ingest(event).isStored(), is(true));
        assertThat(passedOn, contains(event));
    }

    @Test
    void itShouldPassOnEventsOfOtherProcesses() {
        Event event = note("GM");
        store.ingest(event);
        passedOn.clear();

        store.publishRemote(store.query(Filter.newBuilder().build()).getFirst());
        assertThat(passedOn, contains(event));
    }

    // they are passed on after the interceptors have seen them
    @Test
    void itShouldLeaveEventsOfClientsToTheInterceptor() {
        Event reply = note("reply");
        store.addListener((event, local) -> store.ingest(reply));

        new StoreNostrSupport(store).createEvent(note("GM")).block();

        // what the application stores in reaction is not from a client
        assertThat(passedOn, contains(reply));
    }

    @Test
    void itShouldNotPassOnRequestsToVanish() {
        store.ingest(MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "").setKind(62)));
        assertThat(passedOn, is(empty()));
    }
}
