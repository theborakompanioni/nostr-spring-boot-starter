package org.tbk.nostr.client;

import lombok.Builder;
import lombok.Value;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.base.SubscriptionId;
import org.tbk.nostr.proto.CountRequest;
import org.tbk.nostr.proto.CountResult;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.proto.ReqRequest;
import org.tbk.nostr.proto.Response;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;

public interface NostrClientService {

    RelayUri getRelayUri();

    /**
     * Sends the REQ when the returned flux is subscribed, and CLOSE when its consumer cancels.
     *
     * <p>A subscription with the same id is replaced (NIP-01): its consumers complete. Responses the relay sent for
     * the replaced subscription before it received the new REQ cannot be told apart: use unique subscription ids.
     */
    Flux<Response> subscribe(ReqRequest req, SubscribeOptions options);

    default Flux<Response> subscribe(ReqRequest req) {
        return this.subscribe(req, SubscribeOptions.defaultOptions());
    }

    default Flux<Event> subscribeToEvents(ReqRequest req) {
        return this.subscribeToEvents(req, SubscribeOptions.defaultOptions());
    }

    /**
     * The events of the subscription with a valid signature. Ends with a {@link SubscriptionClosedException} carrying
     * the reason of the relay if the relay closes the subscription ({@code CLOSED}), e.g. {@code auth-required:}.
     */
    Flux<Event> subscribeToEvents(ReqRequest req, SubscribeOptions options);

    /**
     * Returns all responses of the relay, starting with the first response received after subscription.
     *
     * <p>Every consumer has its own bounded buffer: a consumer that falls too far behind is terminated with a
     * {@link SlowConsumerException} instead of stalling the connection. Consumers should not block: see the delivery
     * scheduler of the implementation (e.g. {@link SimpleNostrClientService.Builder#deliveryScheduler}).
     */
    Flux<Response> attach();

    /**
     * Returns the responses of the given subscription ({@code EVENT}, {@code EOSE}, {@code CLOSED} and
     * {@code COUNT}), starting with the first response received after subscription. Completes when the subscription
     * is closed.
     *
     * <p>A consumer that falls too far behind is terminated with a {@link SlowConsumerException} and the subscription
     * is closed: its other consumers are terminated with a {@link SlowConsumerException} as well.
     */
    Flux<Response> attachTo(SubscriptionId id);

    /**
     * The events of the subscription with a valid signature. Ends with a {@link SubscriptionClosedException} carrying
     * the reason of the relay if the relay closes the subscription ({@code CLOSED}), e.g. {@code auth-required:}.
     */
    Flux<Event> attachToEvents(SubscriptionId id);

    Mono<Void> close(SubscriptionId id);

    /**
     * Sends the event on subscription and emits the {@code OK} response of the relay. Completes empty if the client is
     * stopped before the relay responds; relays that do not respond are not detected, use a timeout.
     */
    Mono<OkResponse> send(Event event);

    /**
     * Sends the {@code AUTH} event (NIP-42) on subscription and emits the {@code OK} response of the relay, see
     * {@link #send(Event)}.
     */
    Mono<OkResponse> auth(Event event);

    /**
     * Sends the {@code COUNT} request (NIP-45) on subscription and emits the count of the relay. Ends with a
     * {@link SubscriptionClosedException} carrying the reason of the relay if it refuses the request ({@code CLOSED}).
     *
     * <p>Completes empty if the client is stopped before the relay responds; relays not supporting NIP-45 might not
     * respond at all: use a timeout. The query id must not be the id of an open subscription.
     */
    Mono<CountResult> count(CountRequest request);

    boolean isConnected();

    /**
     * Closes the connection and connects again after the given delay, then sends the {@code REQ}s of the open
     * subscriptions again.
     *
     * @return {@code true} if reconnected, {@code false} if the client is not running; ends with an error if the
     * attempt failed, e.g. the relay could not be reached or closed the new connection while it was being set up
     */
    Mono<Boolean> reconnect(Duration delay);

    @Value
    @Builder(toBuilder = true)
    class SubscribeOptions {
        public static SubscribeOptions defaultOptions() {
            return SubscribeOptions.builder().build();
        }

        @Builder.Default
        boolean closeOnEndOfStream = true;
    }
}
