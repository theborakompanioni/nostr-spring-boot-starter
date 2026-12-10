package org.tbk.nostr.client;

import com.google.common.annotations.VisibleForTesting;
import org.tbk.nostr.proto.Response;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Scheduler;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Consumers grouped by a key, e.g. a subscription id. A consumer is registered while it is subscribed. Consumers can
 * have an owner, e.g. the subscription they have been created for, to end the consumers of other owners only.
 */
final class Listeners<K> {
    private static final Object noOwner = new Object();

    // identity equality: a consumer is registered once, owners are compared by identity
    private static final class Registration {
        private final ResponseSink sink;

        private final Object owner;

        private Registration(ResponseSink sink, Object owner) {
            this.sink = sink;
            this.owner = owner;
        }
    }

    private final Map<K, Set<Registration>> registrations = new ConcurrentHashMap<>();

    private final Scheduler scheduler;

    // set by completeAll(): consumers subscribing afterwards are completed right away
    private volatile boolean closed;

    Listeners(Scheduler scheduler) {
        this.scheduler = scheduler;
    }

    Flux<Response> listen(K key, Supplier<ResponseSink> sinkFactory) {
        return listen(key, noOwner, sinkFactory);
    }

    /**
     * The consumer is registered on subscription, i.e. before {@code doOnSubscribe} callbacks downstream are invoked.
     */
    Flux<Response> listen(K key, Object owner, Supplier<ResponseSink> sinkFactory) {
        return Flux.defer(() -> {
            Registration registration = new Registration(sinkFactory.get(), owner);
            add(key, registration);
            if (closed) {
                // completeAll() might not have seen the consumer
                remove(key, registration);
                registration.sink.complete();
            }
            return registration.sink.asFlux(scheduler).doFinally(signal -> remove(key, registration));
        });
    }

    /**
     * @return {@code false} if a consumer overflowed (it has been terminated and removed)
     */
    boolean emit(K key, Response response) {
        return emitTo(key, owner -> true, response);
    }

    /**
     * Emits to the consumers of the given owner and the consumers without owner only.
     *
     * @return {@code false} if a consumer overflowed (it has been terminated and removed)
     */
    boolean emitExceptOtherOwners(K key, Object owner, Response response) {
        return emitTo(key, it -> it == owner || it == noOwner, response);
    }

    /**
     * Emits to the consumers of matching owners only.
     *
     * @return {@code false} if a consumer overflowed (it has been terminated and removed)
     */
    boolean emitTo(K key, Predicate<Object> owners, Response response) {
        Set<Registration> keyRegistrations = registrations.get(key);
        if (keyRegistrations == null) {
            return true;
        }

        boolean accepted = true;
        for (Registration registration : keyRegistrations) {
            if (!owners.test(registration.owner)) {
                continue;
            }
            if (!registration.sink.tryEmit(response)) {
                remove(key, registration);
                accepted = false;
            }
        }
        return accepted;
    }

    void complete(K key) {
        end(key, ResponseSink::complete);
    }

    void error(K key, Throwable error) {
        end(key, sink -> sink.error(error));
    }

    /**
     * Completes the consumers of the given owner and the consumers without owner: consumers of other owners are kept.
     */
    void completeExceptOtherOwners(K key, Object owner) {
        end(key, it -> it == owner || it == noOwner, ResponseSink::complete);
    }

    /**
     * Terminates the consumers of the given owner and the consumers without owner with the error: consumers of other
     * owners are kept.
     */
    void errorExceptOtherOwners(K key, Object owner, Throwable error) {
        end(key, it -> it == owner || it == noOwner, sink -> sink.error(error));
    }

    void completeAll() {
        closed = true;
        Set.copyOf(registrations.keySet()).forEach(this::complete);
    }

    @VisibleForTesting
    int count(K key) {
        Set<Registration> keyRegistrations = registrations.get(key);
        return keyRegistrations == null ? 0 : keyRegistrations.size();
    }

    private void end(K key, Consumer<ResponseSink> action) {
        Set<Registration> keyRegistrations = registrations.remove(key);
        if (keyRegistrations != null) {
            keyRegistrations.forEach(it -> action.accept(it.sink));
        }
    }

    private void end(K key, Predicate<Object> owners, Consumer<ResponseSink> action) {
        List<Registration> ended = new ArrayList<>();
        registrations.computeIfPresent(key, (k, keyRegistrations) -> {
            keyRegistrations.removeIf(it -> owners.test(it.owner) && ended.add(it));
            return keyRegistrations.isEmpty() ? null : keyRegistrations;
        });
        ended.forEach(it -> action.accept(it.sink));
    }

    // add and remove are atomic per key: a consumer must never be added to a set that is being dropped
    private void add(K key, Registration registration) {
        registrations.compute(key, (k, keyRegistrations) -> {
            Set<Registration> result = keyRegistrations != null ? keyRegistrations : ConcurrentHashMap.newKeySet();
            result.add(registration);
            return result;
        });
    }

    private void remove(K key, Registration registration) {
        registrations.computeIfPresent(key, (k, keyRegistrations) -> {
            keyRegistrations.remove(registration);
            return keyRegistrations.isEmpty() ? null : keyRegistrations;
        });
    }
}
