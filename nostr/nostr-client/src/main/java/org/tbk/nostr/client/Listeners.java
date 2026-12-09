package org.tbk.nostr.client;

import com.google.common.annotations.VisibleForTesting;
import org.tbk.nostr.proto.Response;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Scheduler;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Consumers grouped by a key, e.g. a subscription id. A consumer is registered while it is subscribed.
 */
final class Listeners<K> {
    private final Map<K, Set<ResponseSink>> sinks = new ConcurrentHashMap<>();

    private final Scheduler scheduler;

    Listeners(Scheduler scheduler) {
        this.scheduler = scheduler;
    }

    /**
     * The consumer is registered on subscription, i.e. before {@code doOnSubscribe} callbacks downstream are invoked.
     */
    Flux<Response> listen(K key, Supplier<ResponseSink> sinkFactory) {
        return Flux.defer(() -> {
            ResponseSink sink = sinkFactory.get();
            add(key, sink);
            return sink.asFlux(scheduler).doFinally(signal -> remove(key, sink));
        });
    }

    /**
     * @return {@code false} if a consumer overflowed (it has been terminated and removed)
     */
    boolean emit(K key, Response response) {
        Set<ResponseSink> keySinks = sinks.get(key);
        if (keySinks == null) {
            return true;
        }

        boolean accepted = true;
        for (ResponseSink sink : keySinks) {
            if (!sink.tryEmit(response)) {
                remove(key, sink);
                accepted = false;
            }
        }
        return accepted;
    }

    void complete(K key) {
        Set<ResponseSink> keySinks = sinks.remove(key);
        if (keySinks != null) {
            keySinks.forEach(ResponseSink::complete);
        }
    }

    void completeAll() {
        Set.copyOf(sinks.keySet()).forEach(this::complete);
    }

    @VisibleForTesting
    int count(K key) {
        Set<ResponseSink> keySinks = sinks.get(key);
        return keySinks == null ? 0 : keySinks.size();
    }

    // add and remove are atomic per key: a consumer must never be added to a set that is being dropped
    private void add(K key, ResponseSink sink) {
        sinks.compute(key, (k, keySinks) -> {
            Set<ResponseSink> result = keySinks != null ? keySinks : ConcurrentHashMap.newKeySet();
            result.add(sink);
            return result;
        });
    }

    private void remove(K key, ResponseSink sink) {
        sinks.computeIfPresent(key, (k, keySinks) -> {
            keySinks.remove(sink);
            return keySinks.isEmpty() ? null : keySinks;
        });
    }
}
