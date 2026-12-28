package org.tbk.nostr.store.sqlite;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.tbk.nostr.store.StoreException;
import org.tbk.nostr.store.spi.StoreConnection;
import org.tbk.nostr.store.spi.StoreStatement;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SqliteConnectionSourceTest {

    @TempDir
    Path directory;

    private SqliteConnectionSource source;

    @BeforeEach
    void open() {
        HikariDataSource writer = SqliteDataSources.writer("jdbc:sqlite:" + directory.resolve("test.db"));
        source = new SqliteConnectionSource(writer, null, 100, writer::close);
        source.write(c -> {
            c.execute("CREATE TABLE written (value INTEGER)");
            return null;
        });
    }

    @AfterEach
    void close() {
        source.close();
    }

    private static Void insert(StoreConnection c, long value) {
        StoreStatement insert = c.prepare("INSERT INTO written (value) VALUES (?)").bindLong(1, value);
        try {
            insert.execute();
        } finally {
            insert.reset();
        }
        return null;
    }

    private List<Long> written() {
        return source.read(c -> {
            List<Long> values = new ArrayList<>();
            StoreStatement select = c.prepare("SELECT value FROM written ORDER BY value");
            try {
                while (select.step()) {
                    values.add(select.getLong(1));
                }
            } finally {
                select.reset();
            }
            return values;
        });
    }

    private static Thread startAndAwaitWaiting(Runnable write) throws InterruptedException {
        Thread thread = new Thread(write);
        thread.start();
        long deadline = System.nanoTime() + 20_000_000_000L;
        while (thread.getState() != Thread.State.WAITING) {
            assertThat(System.nanoTime()).as("write waits for the writer").isLessThan(deadline);
            Thread.sleep(5);
        }
        return thread;
    }

    @Test
    void itShouldRollBackAFailedWrite() {
        assertThatThrownBy(() -> source.write(c -> {
            insert(c, 1);
            throw new IllegalStateException("failing write");
        })).isInstanceOf(IllegalStateException.class).hasMessage("failing write");

        assertThat(written()).isEmpty();
        source.write(c -> insert(c, 2));
        assertThat(written()).containsExactly(2L);
    }

    @Test
    void itShouldKeepTheOtherWritesOfAGroupIfOneFails() throws InterruptedException {
        CountDownLatch busy = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread first = new Thread(() -> source.write(c -> {
            busy.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return insert(c, 1);
        }));
        first.start();
        busy.await();

        // both wait while the writer is busy: they are committed as one group
        AtomicReference<RuntimeException> failure = new AtomicReference<>();
        Thread failing = startAndAwaitWaiting(() -> {
            try {
                source.write(c -> {
                    insert(c, 2);
                    throw new IllegalStateException("failing write");
                });
            } catch (RuntimeException e) {
                failure.set(e);
            }
        });
        Thread succeeding = startAndAwaitWaiting(() -> source.write(c -> insert(c, 3)));
        release.countDown();
        first.join();
        failing.join();
        succeeding.join();

        assertThat(failure.get()).isInstanceOf(IllegalStateException.class).hasMessage("failing write");
        assertThat(written()).containsExactly(1L, 3L);
    }

    @Test
    void itShouldRefuseWritesWithinAWrite() {
        assertThatThrownBy(() -> source.write(c -> source.write(nested -> insert(nested, 1))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("Nested writes");

        assertThat(written()).isEmpty();
    }

    @Test
    void itShouldRefuseToWorkOnceClosed() {
        source.close();

        assertThatThrownBy(() -> source.write(c -> insert(c, 1))).isInstanceOf(StoreException.class).hasMessage("Store is closed");
        assertThatThrownBy(this::written).isInstanceOf(StoreException.class).hasMessage("Store is closed");
    }
}
