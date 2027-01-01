package org.tbk.nostr.store.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.junit.jupiter.api.Timeout;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.StoreException;
import org.tbk.nostr.store.sqlite.SqliteEventStores;
import org.tbk.nostr.store.testing.TestEvents;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(30)
@ExtendWith(OutputCaptureExtension.class)
class DeferredEventStoreTest {

    @Test
    void itShouldOpenTheStoreOnceItCan() throws InterruptedException {
        AtomicInteger attempts = new AtomicInteger();
        EventStore deferred = DeferredEventStore.retrying("down", true, () -> {
            if (attempts.incrementAndGet() < 3) {
                throw new StoreException("still down");
            }
            return SqliteEventStores.open("jdbc:sqlite::memory:", StoreConfig.defaults());
        }, Duration.ofMillis(200));
        List<Long> published = new CopyOnWriteArrayList<>();
        deferred.addListener((event, local) -> published.add(event.createdAt()));

        try (deferred) {
            assertThatThrownBy(() -> deferred.ingest(TestEvents.event(TestEvents.pubkey(), 1, 1, "x")))
                    .isInstanceOf(StoreException.class).hasMessageContaining("down");

            while (attempts.get() < 3 || !isAvailable(deferred)) {
                Thread.sleep(20);
            }
            assertThat(deferred.ingest(TestEvents.event(TestEvents.pubkey(), 1, 2, "x")).isStored()).isTrue();
            assertThat(published).containsExactly(2L);
        }
        assertThatThrownBy(() -> deferred.query(TestEvents.filter().build())).hasMessageContaining("closed");
    }

    @Test
    void itShouldRemindThatItIsNotAvailable(CapturedOutput output) throws InterruptedException {
        AtomicInteger attempts = new AtomicInteger();
        try (EventStore ignored = DeferredEventStore.retrying("down", false, () -> {
            attempts.incrementAndGet();
            throw new StoreException("still down");
        }, Duration.ofMillis(10))) {
            while (attempts.get() < 8) {
                Thread.sleep(10);
            }
        }
        assertThat(output.toString()).containsOnlyOnce("WARN").contains("The nostr store is still not available: still down");
    }

    private static boolean isAvailable(EventStore store) {
        try {
            store.query(TestEvents.filter().build());
            return true;
        } catch (StoreException e) {
            return false;
        }
    }

    @Test
    void itShouldStopTryingIfThatDoesNotHelp() throws InterruptedException {
        AtomicInteger attempts = new AtomicInteger();
        try (EventStore deferred = DeferredEventStore.retrying("down", false, () -> {
            attempts.incrementAndGet();
            throw new StoreSetupException("wrong database");
        }, Duration.ofMillis(10))) {
            Thread.sleep(300);
            assertThat(attempts).hasValue(1);
            assertThat(deferred.appliesVanish()).isFalse();
            assertThatThrownBy(() -> deferred.query(TestEvents.filter().build())).hasMessageContaining("wrong database");
        }
    }
}
