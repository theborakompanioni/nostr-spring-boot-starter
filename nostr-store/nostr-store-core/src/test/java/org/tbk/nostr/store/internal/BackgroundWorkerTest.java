package org.tbk.nostr.store.internal;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class BackgroundWorkerTest {
    private static final long HOUR_MS = 3_600_000;

    @Test
    void itShouldRunWhenStartedAndWhenWoken() throws InterruptedException {
        Semaphore runs = new Semaphore(0);
        try (BackgroundWorker worker = new BackgroundWorker("test", HOUR_MS, runs::release)) {
            assertThat(runs.tryAcquire(100, TimeUnit.MILLISECONDS)).as("not before the start").isFalse();
            worker.start();
            assertThat(runs.tryAcquire(5, TimeUnit.SECONDS)).isTrue();
            assertThat(runs.tryAcquire(200, TimeUnit.MILLISECONDS)).as("not without a reason").isFalse();

            worker.wake();
            assertThat(runs.tryAcquire(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void itShouldRunOncePerInterval() throws InterruptedException {
        Semaphore runs = new Semaphore(0);
        try (BackgroundWorker worker = new BackgroundWorker("test", 50, runs::release)) {
            worker.start();
            assertThat(runs.tryAcquire(3, 5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void itShouldRunOnceMoreIfWokenDuringARun() throws InterruptedException {
        AtomicInteger runs = new AtomicInteger();
        CountDownLatch firstRunStarted = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Semaphore finished = new Semaphore(0);
        try (BackgroundWorker worker = new BackgroundWorker("test", HOUR_MS, () -> {
            if (runs.incrementAndGet() == 1) {
                firstRunStarted.countDown();
                await(release);
            }
            finished.release();
        })) {
            worker.start();
            assertThat(firstRunStarted.await(5, TimeUnit.SECONDS)).isTrue();
            worker.wake();
            worker.wake();
            release.countDown();

            assertThat(finished.tryAcquire(2, 5, TimeUnit.SECONDS)).isTrue();
            assertThat(finished.tryAcquire(200, TimeUnit.MILLISECONDS)).as("several wake-ups lead to one run").isFalse();
        }
    }

    @Test
    void itShouldKeepRunningAfterAFailure() throws InterruptedException {
        AtomicInteger runs = new AtomicInteger();
        Semaphore succeeded = new Semaphore(0);
        try (BackgroundWorker worker = new BackgroundWorker("test", 50, () -> {
            if (runs.incrementAndGet() == 1) {
                throw new IllegalStateException("test");
            }
            succeeded.release();
        })) {
            worker.start();
            assertThat(succeeded.tryAcquire(5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void itShouldKeepRunningAfterAnError() throws InterruptedException {
        Semaphore runs = new Semaphore(0);
        try (BackgroundWorker worker = new BackgroundWorker("test", 20, () -> {
            runs.release();
            throw new StackOverflowError("test");
        })) {
            worker.start();
            assertThat(runs.tryAcquire(3, 5, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void itShouldStopWhenClosed() throws InterruptedException {
        Semaphore runs = new Semaphore(0);
        BackgroundWorker worker = new BackgroundWorker("test", 20, runs::release);
        worker.start();
        assertThat(runs.tryAcquire(5, TimeUnit.SECONDS)).isTrue();
        assertThat(worker.isClosed()).isFalse();

        worker.close();
        assertThat(worker.isClosed()).isTrue();
        runs.drainPermits();
        assertThat(runs.tryAcquire(200, TimeUnit.MILLISECONDS)).isFalse();

        worker.wake();
        assertThat(runs.tryAcquire(200, TimeUnit.MILLISECONDS)).isFalse();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
