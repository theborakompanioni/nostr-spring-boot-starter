package org.tbk.nostr.client;

import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.tbk.nostr.proto.Response;
import reactor.core.scheduler.Schedulers;
import reactor.test.subscriber.TestSubscriber;

import java.util.concurrent.*;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.tbk.nostr.client.Messages.notice;

@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class ResponseSinkTest {

    @Test
    void itShouldBufferResponsesUpToCapacity() {
        ResponseSink sut = new ResponseSink(2, "Test consumer");
        TestSubscriber<Response> consumer = TestSubscriber.<Response>builder().initialRequest(0).build();
        sut.asFlux(Schedulers.immediate()).subscribe(consumer);

        assertThat(sut.tryEmit(notice("0")), is(true));
        assertThat(sut.tryEmit(notice("1")), is(true));
        assertThat(sut.tryEmit(notice("2")), is(false));

        consumer.request(Long.MAX_VALUE);
        assertThat(consumer.getReceivedOnNext(), contains(notice("0"), notice("1")));
        Throwable error = consumer.expectTerminalError();
        assertThat(error, isA(SlowConsumerException.class));
        assertThat(error.getMessage(), is("Test consumer is too slow: more than 2 responses buffered."));
    }

    @Test
    void itShouldBufferResponsesBeforeSubscription() {
        ResponseSink sut = new ResponseSink(2, "Test consumer");
        sut.tryEmit(notice("0"));

        TestSubscriber<Response> consumer = TestSubscriber.create();
        sut.asFlux(Schedulers.immediate()).subscribe(consumer);

        assertThat(consumer.getReceivedOnNext(), contains(notice("0")));
    }

    @Test
    void itShouldIgnoreResponsesAfterCompletion() {
        ResponseSink sut = new ResponseSink(2, "Test consumer");
        TestSubscriber<Response> consumer = TestSubscriber.create();
        sut.asFlux(Schedulers.immediate()).subscribe(consumer);

        sut.complete();

        assertThat("not an overflow", sut.tryEmit(notice("0")), is(true));
        assertThat(consumer.isTerminatedComplete(), is(true));
        assertThat(consumer.getReceivedOnNext(), is(empty()));
    }

    @RepeatedTest(5)
    void itShouldNotLoseResponsesEmittedConcurrently() throws Exception {
        int threads = 4;
        int responsesPerThread = 1_000;
        ResponseSink sut = new ResponseSink(threads * responsesPerThread, "Test consumer");
        TestSubscriber<Response> consumer = TestSubscriber.create();
        sut.asFlux(Schedulers.immediate()).subscribe(consumer);

        ExecutorService executor = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            for (int t = 0; t < threads; t++) {
                executor.submit(() -> {
                    start.await();
                    for (int i = 0; i < responsesPerThread; i++) {
                        sut.tryEmit(notice("notice " + i));
                    }
                    return null;
                });
            }
            start.countDown();
            executor.shutdown();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS), is(true));
        } finally {
            executor.shutdownNow();
        }
        sut.complete();

        assertThat(consumer.isTerminatedComplete(), is(true));
        assertThat(consumer.getReceivedOnNext(), hasSize(threads * responsesPerThread));
    }
}
