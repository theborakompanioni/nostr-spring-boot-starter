package org.tbk.nostr.client;

import org.tbk.nostr.proto.Response;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Scheduler;

import java.util.concurrent.ArrayBlockingQueue;

/**
 * The bounded buffer of a single consumer. Emitting never blocks: if the buffer is full, the consumer is terminated
 * with a {@link SlowConsumerException}. Responses are delivered on the given scheduler, so a consumer cannot block
 * the emitting thread either.
 */
final class ResponseSink {
    private final Sinks.Many<Response> sink;

    private final int capacity;

    private final String consumerName;

    ResponseSink(int capacity, String consumerName) {
        this.sink = Sinks.many().unicast().onBackpressureBuffer(new ArrayBlockingQueue<>(capacity));
        this.capacity = capacity;
        this.consumerName = consumerName;
    }

    Flux<Response> asFlux(Scheduler scheduler) {
        return sink.asFlux().publishOn(scheduler, 1);
    }

    /**
     * @return {@code false} if the buffer is full, in which case the consumer has been terminated with an error
     */
    synchronized boolean tryEmit(Response response) {
        if (sink.tryEmitNext(response) != Sinks.EmitResult.FAIL_OVERFLOW) {
            return true;
        }
        sink.tryEmitError(new SlowConsumerException("%s is too slow: more than %d responses buffered."
                .formatted(consumerName, capacity)));
        return false;
    }

    synchronized void complete() {
        sink.tryEmitComplete();
    }

    synchronized void error(Throwable error) {
        sink.tryEmitError(error);
    }
}
