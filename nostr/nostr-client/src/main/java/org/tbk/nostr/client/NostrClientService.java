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
     * <p>A subscription with the same id is replaced (NIP-01): its consumers complete. Use unique ids: late responses
     * of the replaced subscription cannot be told apart.
     */
    Flux<Response> subscribe(ReqRequest req, SubscribeOptions options);

    default Flux<Response> subscribe(ReqRequest req) {
        return this.subscribe(req, SubscribeOptions.defaultOptions());
    }

    default Flux<Event> subscribeToEvents(ReqRequest req) {
        return this.subscribeToEvents(req, SubscribeOptions.defaultOptions());
    }

    /**
     * The events of the subscription with a valid signature. Ends with a {@link SubscriptionClosedException} if the
     * relay closes the subscription.
     */
    Flux<Event> subscribeToEvents(ReqRequest req, SubscribeOptions options);

    /**
     * Returns all responses of the relay, starting with the first response received after subscription.
     *
     * <p>Every consumer has its own bounded buffer: a consumer that falls too far behind is terminated with a
     * {@link SlowConsumerException}. Consumers should not block.
     */
    Flux<Response> attach();

    /**
     * Returns the responses of the given subscription ({@code EVENT}, {@code EOSE}, {@code CLOSED} and
     * {@code COUNT}), starting with the first response received after subscription. Completes when the subscription
     * is closed.
     *
     * <p>If a consumer falls too far behind, the subscription is closed and all its consumers are terminated with a
     * {@link SlowConsumerException}.
     */
    Flux<Response> attachTo(SubscriptionId id);

    /**
     * The events of the subscription with a valid signature. Ends with a {@link SubscriptionClosedException} if the
     * relay closes the subscription.
     */
    Flux<Event> attachToEvents(SubscriptionId id);

    Mono<Void> close(SubscriptionId id);

    /**
     * Sends the event on subscription and emits the {@code OK} response of the relay. While the connection is lost, it
     * waits for the reconnect (after the subscriptions have been reopened); it is sent again if the connection is lost
     * before the relay answered. Ends with a {@link ClientStoppedException} if the client stops first. Use a timeout.
     */
    Mono<OkResponse> send(Event event);

    /**
     * Sends the {@code AUTH} event (NIP-42) on subscription and emits the {@code OK} response of the relay. Ends with a
     * {@link ConnectionLostException} if not connected or if the connection is lost before the relay answered (the
     * challenge belongs to that connection): authenticate again on the new connection. Ends with a
     * {@link ClientStoppedException} if the client stops first. Use a timeout.
     */
    Mono<OkResponse> auth(Event event);

    /**
     * Sends the {@code COUNT} request (NIP-45) on subscription and emits the count of the relay. Ends with a
     * {@link SubscriptionClosedException} if the relay refuses it, with a {@link ClientStoppedException} if the client
     * stops first. Waits for the reconnect like {@link #send(Event)}. Use a timeout: relays not supporting NIP-45 might
     * not respond. Use a unique id per request: a late reply to an earlier request with the same id (e.g. after a
     * timeout) would be taken for the count.
     */

    Mono<CountResult> count(CountRequest request);

    boolean isConnected();

    /**
     * Connects again after the given delay and sends the {@code REQ}s of the open subscriptions again.
     *
     * @return {@code true} if reconnected, {@code false} if the client is not running; ends with an error if the
     *     attempt failed
     */
    Mono<Boolean> reconnect(Duration delay);

    /**
     * Stops the client because it cannot connect to the relay anymore, e.g. when reconnecting has been given up.
     * Does nothing by default.
     */
    default void giveUp(Throwable cause) {
    }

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
