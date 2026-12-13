package org.tbk.nostr.store.internal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * Runs a task on its own thread: once at the start, whenever woken, and at least once per interval.
 * A failing run is logged and tried again with the next one.
 */
public final class BackgroundWorker implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(BackgroundWorker.class);

    private final Runnable task;
    private final long intervalMs;
    private final Semaphore signal = new Semaphore(0);
    private final Thread thread;
    private volatile boolean closed;

    public BackgroundWorker(String name, long intervalMs, Runnable task) {
        this.task = task;
        this.intervalMs = intervalMs;
        this.thread = new Thread(this::run, name);
        this.thread.setDaemon(true);
    }

    public void start() {
        thread.start();
    }

    /**
     * Runs the task soon. Wake-ups during a run lead to one more run.
     */
    public void wake() {
        signal.release();
    }

    public boolean isClosed() {
        return closed;
    }

    private void run() {
        while (!closed) {
            try {
                task.run();
            } catch (Throwable e) {
                // never ends the thread: the task is tried again
                log.warn("Background task {} failed", thread.getName(), e);
            }
            try {
                if (!closed) {
                    signal.tryAcquire(intervalMs, TimeUnit.MILLISECONDS);
                    signal.drainPermits();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * Stops after the current run. The task should check {@link #isClosed()} between its steps.
     */
    @Override
    public void close() {
        closed = true;
        signal.release();
        if (Thread.currentThread() != thread) {
            try {
                thread.join(10_000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
