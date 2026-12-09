package org.tbk.nostr.client;

import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.tbk.nostr.proto.Response;
import reactor.core.scheduler.Schedulers;
import reactor.test.subscriber.TestSubscriber;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.is;
import static org.tbk.nostr.client.Messages.notice;

@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ListenersTest {
    private static final String key = "key";

    private final Listeners<String> sut = new Listeners<>(Schedulers.immediate());

    @Test
    void itShouldRegisterConsumersWhileSubscribed() {
        TestSubscriber<Response> consumer = TestSubscriber.create();
        sut.listen(key, () -> new ResponseSink(16, "test")).subscribe(consumer);
        assertThat(sut.count(key), is(1));

        consumer.cancel();
        assertThat(sut.count(key), is(0));
    }

    @Test
    void itShouldUnregisterConsumersOnCompletion() {
        TestSubscriber<Response> consumer = TestSubscriber.create();
        sut.listen(key, () -> new ResponseSink(16, "test")).subscribe(consumer);

        sut.complete(key);

        assertThat(consumer.isTerminatedComplete(), is(true));
        assertThat(sut.count(key), is(0));
    }

    @Test
    void itShouldUnregisterOverflowingConsumers() {
        TestSubscriber<Response> slow = TestSubscriber.<Response>builder().initialRequest(0).build();
        TestSubscriber<Response> fast = TestSubscriber.create();
        sut.listen(key, () -> new ResponseSink(1, "test")).subscribe(slow);
        sut.listen(key, () -> new ResponseSink(1, "test")).subscribe(fast);

        assertThat(sut.emit(key, notice("0")), is(true));
        assertThat(sut.emit(key, notice("1")), is(false));

        assertThat(sut.count(key), is(1));
        assertThat(fast.getReceivedOnNext().size(), is(2));
    }

    @Test
    void itShouldCompleteAllKeys() {
        TestSubscriber<Response> a = TestSubscriber.create();
        TestSubscriber<Response> b = TestSubscriber.create();
        sut.listen("a", () -> new ResponseSink(16, "test")).subscribe(a);
        sut.listen("b", () -> new ResponseSink(16, "test")).subscribe(b);

        sut.completeAll();

        assertThat(a.isTerminatedComplete(), is(true));
        assertThat(b.isTerminatedComplete(), is(true));
    }

    @Test
    void itShouldCompleteConsumersOfOwnerAndWithoutOwner() {
        Object owner = new Object();
        TestSubscriber<Response> owned = TestSubscriber.create();
        TestSubscriber<Response> other = TestSubscriber.create();
        TestSubscriber<Response> unowned = TestSubscriber.create();
        sut.listen(key, owner, () -> new ResponseSink(16, "test")).subscribe(owned);
        sut.listen(key, new Object(), () -> new ResponseSink(16, "test")).subscribe(other);
        sut.listen(key, () -> new ResponseSink(16, "test")).subscribe(unowned);

        sut.completeExceptOtherOwners(key, owner);

        assertThat(owned.isTerminatedComplete(), is(true));
        assertThat(unowned.isTerminatedComplete(), is(true));
        assertThat(other.isTerminated(), is(false));
        assertThat(sut.count(key), is(1));
    }

    @Test
    void itShouldErrorConsumersOfOwnerAndWithoutOwner() {
        Object owner = new Object();
        TestSubscriber<Response> owned = TestSubscriber.create();
        TestSubscriber<Response> other = TestSubscriber.create();
        TestSubscriber<Response> unowned = TestSubscriber.create();
        sut.listen(key, owner, () -> new ResponseSink(16, "test")).subscribe(owned);
        sut.listen(key, new Object(), () -> new ResponseSink(16, "test")).subscribe(other);
        sut.listen(key, () -> new ResponseSink(16, "test")).subscribe(unowned);

        IllegalStateException error = new IllegalStateException("test");
        sut.errorExceptOtherOwners(key, owner, error);

        assertThat(owned.expectTerminalError(), is(error));
        assertThat(unowned.expectTerminalError(), is(error));
        assertThat(other.isTerminated(), is(false));
        assertThat(sut.count(key), is(1));
    }

    @RepeatedTest(5)
    void itShouldNotLeakConsumersSubscribingAndCancellingConcurrently() throws Exception {
        int threads = 8;
        int iterations = 500;
        ExecutorService executor = Executors.newFixedThreadPool(threads + 1);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Future<?> emitter = executor.submit(() -> {
                await(start);
                for (int i = 0; i < threads * iterations; i++) {
                    sut.emit(key, notice("notice " + i));
                }
            });
            List<Future<?>> consumers = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                consumers.add(executor.submit(() -> {
                    await(start);
                    for (int i = 0; i < iterations; i++) {
                        TestSubscriber<Response> consumer = TestSubscriber.create();
                        sut.listen(key, () -> new ResponseSink(threads * iterations, "test")).subscribe(consumer);
                        if (i % 2 == 0) {
                            consumer.cancel();
                        } else {
                            sut.complete(key);
                        }
                    }
                }));
            }

            start.countDown();
            emitter.get(10, TimeUnit.SECONDS);
            for (Future<?> consumer : consumers) {
                consumer.get(10, TimeUnit.SECONDS);
            }

            assertThat(sut.count(key), is(0));
        } finally {
            executor.shutdownNow();
        }
    }

    @RepeatedTest(5)
    void itShouldTerminateEveryConsumerCompletedConcurrently() throws Exception {
        int consumerCount = 1_000;
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            List<TestSubscriber<Response>> consumers = new CopyOnWriteArrayList<>();
            CountDownLatch start = new CountDownLatch(1);
            Future<?> subscribing = executor.submit(() -> {
                await(start);
                for (int i = 0; i < consumerCount; i++) {
                    TestSubscriber<Response> consumer = TestSubscriber.create();
                    consumers.add(consumer);
                    sut.listen(key, () -> new ResponseSink(16, "test")).subscribe(consumer);
                }
            });
            Future<?> completing = executor.submit(() -> {
                await(start);
                while (!subscribing.isDone()) {
                    sut.complete(key);
                }
            });

            start.countDown();
            subscribing.get(10, TimeUnit.SECONDS);
            completing.get(10, TimeUnit.SECONDS);
            sut.complete(key);

            // every consumer is either still registered or has been completed: none is left behind
            assertThat(consumers.stream().map(TestSubscriber::isTerminatedComplete).toList(), everyItem(is(true)));
            assertThat(sut.count(key), is(0));
        } finally {
            executor.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
