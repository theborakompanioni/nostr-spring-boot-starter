package org.tbk.nostr.store.testing;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.IngestResult;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.StoredEvent;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.tbk.nostr.store.testing.TestEvents.event;
import static org.tbk.nostr.store.testing.TestEvents.hex;
import static org.tbk.nostr.store.testing.TestEvents.idHex;
import static org.tbk.nostr.store.testing.TestEvents.tag;

/**
 * Concurrent writers must leave exactly one current version per address, and deleted events must not survive.
 */
public abstract class AbstractWriteRaceTest {
    private static final long NOW = 1_700_000_000L;
    private static final int WRITERS = 16;

    private EventStore store;

    protected abstract StoreTestSupport support();

    @AfterEach
    void closeStore() {
        if (store != null) {
            store.close();
        }
    }

    @Test
    void itShouldKeepTheLatestVersionOfEveryAddress() throws Exception {
        store = support().open(StoreConfig.builder().clock(() -> NOW).build());
        Random random = new Random(42);

        // 2,400 versions of 40 addresses: profiles, follow lists and addressable events
        Map<String, List<Event>> versions = new HashMap<>();
        List<Event> all = new ArrayList<>();
        for (int a = 0; a < 10; a++) {
            byte[] author = TestEvents.bytes(random, 32);
            for (int address = 0; address < 4; address++) {
                int kind = address == 0 ? 0 : address == 1 ? 3 : 30_023;
                String d = address < 2 ? "" : "article-" + address;
                List<Event> list = versions.computeIfAbsent(kind + ":" + hex(author) + ":" + d, k -> new ArrayList<>());
                for (int v = 0; v < 60; v++) {
                    // few distinct timestamps: ties are decided by the lowest id
                    long createdAt = NOW - random.nextInt(20);
                    Event version = kind == 30_023
                            ? event(author, kind, createdAt, "v" + v, tag("d", d), tag("t", "v" + v))
                            : event(author, kind, createdAt, "v" + v, tag("p", hex(TestEvents.bytes(random, 32))));
                    list.add(version);
                    all.add(version);
                }
            }
        }
        assertThat(versions).hasSize(40);
        Collections.shuffle(all, random);

        ingestConcurrently(all);

        List<StoredEvent> stored = store.query(TestEvents.filter().setLimit(1_000).build());
        assertThat(stored).hasSize(40);
        assertThat(support().countRows("nostr_store_event")).isEqualTo(40);
        for (List<Event> list : versions.values()) {
            Event latest = list.stream().min(Comparator.comparingLong(Event::getCreatedAt).reversed()
                    .thenComparing(it -> it.getId().toByteArray(), Arrays::compareUnsigned)).orElseThrow();
            assertThat(store.findById(latest.getId().toByteArray())).as("latest version %s", idHex(latest)).isPresent();
        }
        // no index entries of replaced versions are left: 10 authors × (1 "p" + 1 "p" + 2 × ("d" + "t"))
        assertThat(support().countRows("nostr_store_event_tag")).isEqualTo(60);
    }

    @Test
    void itShouldNotLetDeletedEventsSurvive() throws Exception {
        store = support().open(StoreConfig.builder().clock(() -> NOW).build());
        Random random = new Random(43);

        List<Event> all = new ArrayList<>();
        List<Event> notes = new ArrayList<>();
        for (int a = 0; a < 20; a++) {
            byte[] author = TestEvents.bytes(random, 32);
            for (int i = 0; i < 15; i++) {
                Event note = event(author, 1, NOW - 100, "note " + i, tag("t", "x"));
                notes.add(note);
                all.add(note);
                all.add(event(author, 5, NOW, "", tag("e", idHex(note))));
            }
        }
        Collections.shuffle(all, random);

        ingestConcurrently(all);

        // whichever arrived first: the note is deleted or refused
        for (Event note : notes) {
            assertThat(store.findById(note.getId().toByteArray())).isEmpty();
        }
        assertThat(support().countRows("nostr_store_event")).isEqualTo(notes.size());
        // no index entries of the notes are left: one "e" per request
        assertThat(support().countRows("nostr_store_event_tag")).isEqualTo(notes.size());
    }

    private void ingestConcurrently(List<Event> events) throws Exception {
        ExecutorService executor = Executors.newFixedThreadPool(WRITERS);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int w = 0; w < WRITERS; w++) {
                int writer = w;
                futures.add(executor.submit(() -> {
                    for (int i = writer; i < events.size(); i += WRITERS) {
                        IngestResult result = store.ingest(events.get(i));
                        assertThat(result.status()).isNotIn(IngestResult.Status.FAILED, IngestResult.Status.INVALID);
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get(5, TimeUnit.MINUTES);
            }
        } finally {
            executor.shutdownNow();
        }
    }
}
