package org.tbk.nostr.store.postgres;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.testing.TestEvents;

import java.sql.Connection;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

class PostgresLiveDeliveryTest {
    private static final StoreConfig CONFIG = StoreConfig.builder().build();

    private final PostgresTestSupport support = new PostgresTestSupport();

    private static void await(String what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as(what).isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    private static List<Event> events(int count) {
        List<Event> events = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            events.add(TestEvents.event(TestEvents.pubkey(), 1, 1_000 + i, "note " + i));
        }
        return events;
    }

    @Test
    void itShouldDeliverEventsOfOtherProcessesOnce() throws Exception {
        support.createDatabase();
        try (PostgresEventStore a = support.openSameDatabase(CONFIG, PostgresStoreSettings.defaults());
             PostgresEventStore b = support.openSameDatabase(CONFIG, PostgresStoreSettings.defaults())) {
            List<String> seenByA = new CopyOnWriteArrayList<>();
            List<String> seenByB = new CopyOnWriteArrayList<>();
            a.addListener((event, local) -> seenByA.add(TestEvents.hex(event.id()) + ":" + local));
            b.addListener((event, local) -> seenByB.add(TestEvents.hex(event.id()) + ":" + local));
            await("listeners connect", () -> a.liveDelivery().isConnected() && b.liveDelivery().isConnected());

            List<Event> single = events(3);
            single.forEach(a::ingest);
            // enough for several notifications
            List<Event> batch = events(1_500);
            a.ingestAll(batch);
            Event fromB = events(1).getFirst();
            b.ingest(fromB);
            // a duplicate is not announced
            a.ingest(single.getFirst());

            await("b receives the events of a", () -> seenByB.size() >= 1_504);
            await("a receives the event of b", () -> seenByA.size() >= 1_504);
            Thread.sleep(300);

            List<String> expectedByB = new ArrayList<>();
            single.forEach(it -> expectedByB.add(TestEvents.idHex(it) + ":false"));
            batch.forEach(it -> expectedByB.add(TestEvents.idHex(it) + ":false"));
            expectedByB.add(TestEvents.idHex(fromB) + ":true");
            assertThat(seenByB).containsExactlyInAnyOrderElementsOf(expectedByB);
            // within one transaction, events arrive in the order they were stored
            assertThat(seenByB.subList(0, 3)).containsExactly(expectedByB.get(0), expectedByB.get(1), expectedByB.get(2));
            assertThat(seenByA).hasSize(1_504).contains(TestEvents.idHex(fromB) + ":false")
                    .contains(TestEvents.idHex(single.getFirst()) + ":true");
        }
    }

    @Test
    void itShouldCatchUpAfterTheListenerLostItsConnection() throws Exception {
        support.createDatabase();
        PostgresStoreSettings settings = PostgresStoreSettings.defaults().withReconnectDelayMs(1_500);
        try (PostgresEventStore a = support.openSameDatabase(CONFIG, settings);
             PostgresEventStore b = support.openSameDatabase(CONFIG, settings)) {
            List<String> seenByB = new CopyOnWriteArrayList<>();
            b.addListener((event, local) -> seenByB.add(TestEvents.hex(event.id())));
            await("listener connects", () -> b.liveDelivery().isConnected());

            List<Event> before = events(20);
            a.ingestAll(before);
            await("b receives", () -> seenByB.size() == 20);

            int pid = b.liveDelivery().backendPid();
            try (Connection connection = support.connect(); Statement statement = connection.createStatement()) {
                statement.execute("SELECT pg_terminate_backend(" + pid + ")");
            }
            await("listener notices", () -> !b.liveDelivery().isConnected());

            // nobody listens for b now
            List<Event> missed = events(50);
            a.ingestAll(missed);
            assertThat(b.liveDelivery().isConnected()).isFalse();

            await("listener reconnects", () -> b.liveDelivery().isConnected());
            assertThat(b.liveDelivery().backendPid()).isNotEqualTo(pid);
            List<Event> after = events(5);
            a.ingestAll(after);

            await("b catches up", () -> seenByB.size() >= 75);
            Thread.sleep(300);
            List<String> expected = new ArrayList<>();
            before.forEach(it -> expected.add(TestEvents.idHex(it)));
            missed.forEach(it -> expected.add(TestEvents.idHex(it)));
            after.forEach(it -> expected.add(TestEvents.idHex(it)));
            assertThat(seenByB).containsExactlyElementsOf(expected);
        }
    }

    @Test
    void itShouldSendNothingIfSwitchedOff() throws Exception {
        support.createDatabase();
        try (PostgresEventStore a = support.openSameDatabase(CONFIG, PostgresStoreSettings.defaults().withLiveDelivery(false));
             PostgresEventStore b = support.openSameDatabase(CONFIG, PostgresStoreSettings.defaults())) {
            List<String> seenByB = new CopyOnWriteArrayList<>();
            b.addListener((event, local) -> seenByB.add(TestEvents.hex(event.id())));
            await("listener connects", () -> b.liveDelivery().isConnected());
            assertThat(a.liveDelivery()).isNull();

            a.ingestAll(events(5));
            Thread.sleep(1_000);
            assertThat(seenByB).isEmpty();
        }
    }
}
