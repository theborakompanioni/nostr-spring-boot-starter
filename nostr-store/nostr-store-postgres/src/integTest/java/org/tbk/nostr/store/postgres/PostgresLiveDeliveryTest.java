package org.tbk.nostr.store.postgres;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.testing.TestEvents;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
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

    /**
     * Stores one more event. Events of a process arrive in the order they were stored: once this one has arrived,
     * none of the earlier ones is on its way.
     */
    private static String storeLast(PostgresEventStore store) {
        Event last = events(1).getFirst();
        assertThat(store.ingest(last).isStored()).isTrue();
        return TestEvents.idHex(last);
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

            String lastOfA = storeLast(a);
            String lastOfB = storeLast(b);
            await("b receives the events of a", () -> seenByB.contains(lastOfA + ":false"));
            await("a receives the events of b", () -> seenByA.contains(lastOfB + ":false"));

            List<String> expectedByB = new ArrayList<>();
            single.forEach(it -> expectedByB.add(TestEvents.idHex(it) + ":false"));
            batch.forEach(it -> expectedByB.add(TestEvents.idHex(it) + ":false"));
            expectedByB.add(TestEvents.idHex(fromB) + ":true");
            expectedByB.add(lastOfA + ":false");
            expectedByB.add(lastOfB + ":true");
            assertThat(seenByB).containsExactlyInAnyOrderElementsOf(expectedByB);
            // within one transaction, events arrive in the order they were stored
            assertThat(seenByB.subList(0, 3)).containsExactly(expectedByB.get(0), expectedByB.get(1), expectedByB.get(2));
            assertThat(seenByA).hasSize(1_506).contains(TestEvents.idHex(fromB) + ":false")
                    .contains(TestEvents.idHex(single.getFirst()) + ":true");
        }
    }

    @Test
    void itShouldCatchUpAfterTheListenerLostItsConnection() throws Exception {
        support.createDatabase();
        PostgresStoreSettings settings = PostgresStoreSettings.defaults().withReconnectDelayMs(200);
        AtomicBoolean refused = new AtomicBoolean();
        Callable<Connection> listenerConnections = () -> {
            if (refused.get()) {
                throw new SQLException("refused");
            }
            return support.connect();
        };
        HikariDataSource pool = new HikariDataSource();
        pool.setDataSource(support.dataSource());
        pool.setMaximumPoolSize(2);
        try (PostgresEventStore a = support.openSameDatabase(CONFIG, settings);
             PostgresEventStore b = PostgresEventStores.open(pool, listenerConnections, CONFIG, settings, pool::close)) {
            List<String> seenByB = new CopyOnWriteArrayList<>();
            b.addListener((event, local) -> seenByB.add(TestEvents.hex(event.id())));
            await("listener connects", () -> b.liveDelivery().isConnected());

            List<Event> before = events(20);
            a.ingestAll(before);
            await("b receives", () -> seenByB.size() == 20);
            // more than two pages of the catch-up
            List<Event> missed = events(2_500);

            int pid = b.liveDelivery().backendPid();
            refused.set(true);
            try (Connection connection = support.connect(); Statement statement = connection.createStatement()) {
                statement.execute("SELECT pg_terminate_backend(" + pid + ")");
            }
            await("listener notices", () -> !b.liveDelivery().isConnected());

            // nobody listens for b now
            a.ingestAll(missed);
            assertThat(b.liveDelivery().isConnected()).isFalse();

            refused.set(false);
            await("listener reconnects", () -> b.liveDelivery().isConnected());
            assertThat(b.liveDelivery().backendPid()).isNotEqualTo(pid);
            List<Event> after = events(5);
            a.ingestAll(after);

            String last = storeLast(a);
            await("b catches up", () -> seenByB.contains(last));
            List<String> expected = new ArrayList<>();
            before.forEach(it -> expected.add(TestEvents.idHex(it)));
            missed.forEach(it -> expected.add(TestEvents.idHex(it)));
            after.forEach(it -> expected.add(TestEvents.idHex(it)));
            expected.add(last);
            assertThat(seenByB).containsExactlyElementsOf(expected);
        }
    }

    @Test
    void itShouldNotPassOnEventsStoredBeforeItListened() throws Exception {
        itShouldNotPassOnEventsStoredBeforeItListened(PostgresStoreSettings.defaults().withReconnectDelayMs(1_500));
    }

    private void itShouldNotPassOnEventsStoredBeforeItListened(PostgresStoreSettings settings) throws Exception {
        support.createDatabase();
        try (PostgresEventStore a = support.openSameDatabase(CONFIG, settings)) {
            a.ingestAll(events(20));
            try (PostgresEventStore b = support.openSameDatabase(CONFIG, settings)) {
                List<String> seenByB = new CopyOnWriteArrayList<>();
                b.addListener((event, local) -> seenByB.add(TestEvents.hex(event.id())));
                await("listener connects", () -> b.liveDelivery().isConnected());

                int pid = b.liveDelivery().backendPid();
                try (Connection connection = support.connect(); Statement statement = connection.createStatement()) {
                    statement.execute("SELECT pg_terminate_backend(" + pid + ")");
                }
                await("listener reconnects", () -> b.liveDelivery().isConnected() && b.liveDelivery().backendPid() != pid);

                List<Event> after = events(5);
                a.ingestAll(after);
                String last = storeLast(a);
                await("b receives", () -> seenByB.contains(last));
                List<String> expected = new ArrayList<>(after.stream().map(TestEvents::idHex).toList());
                expected.add(last);
                assertThat(seenByB).containsExactlyElementsOf(expected);
            }
        }
    }

    @Test
    void itShouldNotPassOnEventsStoredBeforeItListenedWithoutCatchUpWindow() throws Exception {
        itShouldNotPassOnEventsStoredBeforeItListened(PostgresStoreSettings.defaults().withCatchUpWindow(0).withReconnectDelayMs(1_500));
    }

    @Test
    void itShouldReconnectIfTheDatabaseStopsAnswering() throws Exception {
        // a container of its own: it is paused
        // postgres:18.7-alpine3.25
        try (PostgreSQLContainer container = new PostgreSQLContainer("postgres@sha256:8b91ad9fee480dd9c050dd82285299bd6922db2a7cf19afb00fdb936ec561ce5");
             HikariDataSource pool = new HikariDataSource()) {
            container.start();
            pool.setJdbcUrl(container.getJdbcUrl());
            pool.setUsername(container.getUsername());
            pool.setPassword(container.getPassword());
            pool.setMaximumPoolSize(2);

            PostgresStoreSettings settings = PostgresStoreSettings.defaults().withListenerTimeoutMs(2_000);
            HikariListenerConnections listenerConnections = new HikariListenerConnections(pool);
            try (PostgresEventStore store = PostgresEventStores.open(pool, listenerConnections, CONFIG, settings, listenerConnections::close)) {
                await("listener connects", () -> store.liveDelivery().isConnected());
                int pid = store.liveDelivery().backendPid();

                container.getDockerClient().pauseContainerCmd(container.getContainerId()).exec();
                try {
                    await("listener notices", () -> !store.liveDelivery().isConnected());
                } finally {
                    container.getDockerClient().unpauseContainerCmd(container.getContainerId()).exec();
                }
                await("listener reconnects", () -> store.liveDelivery().isConnected() && store.liveDelivery().backendPid() != pid);
            }
        }
    }

    @Test
    void itShouldNotPassOnEventsThatExpiredOnTheWay() throws Exception {
        support.createDatabase();
        long now = 2_000;
        try (PostgresEventStore a = support.openSameDatabase(StoreConfig.builder().clock(() -> now).build(), PostgresStoreSettings.defaults());
             PostgresEventStore late = support.openSameDatabase(StoreConfig.builder().clock(() -> now + 100).build(), PostgresStoreSettings.defaults())) {
            List<String> seen = new CopyOnWriteArrayList<>();
            late.addListener((event, local) -> seen.add(TestEvents.hex(event.id())));
            await("listeners connect", () -> a.liveDelivery().isConnected() && late.liveDelivery().isConnected());

            Event expiring = TestEvents.event(TestEvents.pubkey(), 1, 1_000, "expiring", TestEvents.tag("expiration", Long.toString(now + 50)));
            Event lasting = TestEvents.event(TestEvents.pubkey(), 1, 1_000, "lasting");
            assertThat(a.ingest(expiring).isStored()).isTrue();
            assertThat(a.ingest(lasting).isStored()).isTrue();

            // events arrive in the order they were stored
            await("the later event arrives", () -> !seen.isEmpty());
            assertThat(seen).containsExactly(TestEvents.idHex(lasting));
        }
    }

    @Test
    void itShouldSendNothingIfSwitchedOff() throws Exception {
        support.createDatabase();
        try (PostgresEventStore a = support.openSameDatabase(CONFIG, PostgresStoreSettings.defaults().withLiveDelivery(false));
             PostgresEventStore b = support.openSameDatabase(CONFIG, PostgresStoreSettings.defaults());
             PostgresEventStore c = support.openSameDatabase(CONFIG, PostgresStoreSettings.defaults())) {
            List<String> seenByB = new CopyOnWriteArrayList<>();
            b.addListener((event, local) -> seenByB.add(TestEvents.hex(event.id())));
            await("listener connects", () -> b.liveDelivery().isConnected());
            assertThat(a.liveDelivery()).isNull();

            a.ingestAll(events(5));
            // the database passes notifications on in the order of their commits
            String later = storeLast(c);
            await("b receives the event of c", () -> seenByB.contains(later));
            assertThat(seenByB).containsExactly(later);
        }
    }
}
