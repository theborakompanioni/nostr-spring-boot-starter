package org.tbk.nostr.client;

import com.google.protobuf.ByteString;
import org.tbk.nostr.base.SubscriptionId;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.proto.Response;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;

import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * Routes each response of a relay to the consumers interested in it: consumers of all responses, consumers of a
 * subscription (by subscription id) and senders awaiting an {@code OK} (by event id).
 *
 * <p>Routing never blocks: every consumer has its own bounded buffer, see {@link ResponseSink}.
 */
final class ResponseRouter {
    private enum Scope { ALL }

    private final Listeners<Scope> all;

    private final Listeners<SubscriptionId> bySubscriptionId;

    private final Listeners<ByteString> byEventId;

    private final int bufferSize;

    private final Consumer<SubscriptionId> onSubscriptionOverflow;

    ResponseRouter(Scheduler scheduler, int bufferSize, Consumer<SubscriptionId> onSubscriptionOverflow) {
        this.all = new Listeners<>(scheduler);
        this.bySubscriptionId = new Listeners<>(scheduler);
        this.byEventId = new Listeners<>(scheduler);
        this.bufferSize = bufferSize;
        this.onSubscriptionOverflow = onSubscriptionOverflow;
    }

    Flux<Response> listen() {
        return all.listen(Scope.ALL, () -> new ResponseSink(bufferSize, "Consumer of all responses"));
    }

    Flux<Response> listen(SubscriptionId id) {
        return bySubscriptionId.listen(id, () -> subscriptionSink(id));
    }

    /**
     * Listens to the subscription on behalf of an owner, see {@link #completeExceptOtherOwners(SubscriptionId, Object)}.
     */
    Flux<Response> listen(SubscriptionId id, Object owner) {
        return bySubscriptionId.listen(id, owner, () -> subscriptionSink(id));
    }

    /**
     * Completes empty if the router is completed before the {@code OK} arrives.
     */
    Mono<OkResponse> listenForOk(ByteString eventId) {
        return byEventId.listen(eventId, () -> new ResponseSink(1, "Consumer of OK"))
                .next()
                .map(Response::getOk);
    }

    void route(Response response) {
        all.emit(Scope.ALL, response);

        MoreResponses.subscriptionId(response).ifPresent(id -> {
            if (!bySubscriptionId.emit(id, response)) {
                onOverflow(id);
            }
        });

        if (response.hasOk()) {
            byEventId.emit(response.getOk().getEventId(), response);
        }
    }

    /**
     * Routes the response only to the consumers of all responses.
     */
    void routeToAll(Response response) {
        all.emit(Scope.ALL, response);
    }

    /**
     * Routes the response only to the consumers of the subscription listening on behalf of matching owners. A consumer
     * that is too slow ends on its own.
     */
    void routeTo(SubscriptionId id, Predicate<Object> owners, Response response) {
        bySubscriptionId.emitTo(id, owners, response);
    }

    /**
     * Routes the response only to the consumers of the subscription listening on behalf of the given owner and the
     * ones without owner, see {@link #completeExceptOtherOwners(SubscriptionId, Object)}. A consumer that is too slow
     * ends on its own: the subscription (possibly a newer one with the same id) is not closed.
     */
    void routeExceptOtherOwners(SubscriptionId id, Object owner, Response response) {
        bySubscriptionId.emitExceptOtherOwners(id, owner, response);
    }

    private void onOverflow(SubscriptionId id) {
        // the subscription ends for all of its consumers: none of them must mistake that for a normal end
        bySubscriptionId.error(id, new SlowConsumerException(
                "Subscription '%s' has been closed: a consumer of it is too slow.".formatted(id.getId())));
        onSubscriptionOverflow.accept(id);
    }

    /**
     * Completes the consumers listening on behalf of the given owner and the ones without owner (e.g. of
     * {@link #listen(SubscriptionId)}): consumers of other owners (e.g. a subscription with the same id) are kept.
     */
    void completeExceptOtherOwners(SubscriptionId id, Object owner) {
        bySubscriptionId.completeExceptOtherOwners(id, owner);
    }

    /**
     * Like {@link #completeExceptOtherOwners(SubscriptionId, Object)}, terminating the consumers with the error.
     */
    void errorExceptOtherOwners(SubscriptionId id, Object owner, Throwable error) {
        bySubscriptionId.errorExceptOtherOwners(id, owner, error);
    }

    /**
     * Terminates the consumers of the {@code OK} of the event with the error.
     */
    void errorOk(ByteString eventId, Throwable error) {
        byEventId.error(eventId, error);
    }

    void completeAll() {
        all.completeAll();
        bySubscriptionId.completeAll();
        byEventId.completeAll();
    }

    private ResponseSink subscriptionSink(SubscriptionId id) {
        return new ResponseSink(bufferSize, "Consumer of subscription '%s'".formatted(id.getId()));
    }
}
