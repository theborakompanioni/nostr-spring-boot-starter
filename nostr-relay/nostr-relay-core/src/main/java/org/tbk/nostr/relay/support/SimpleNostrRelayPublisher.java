package org.tbk.nostr.relay.support;

import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.tbk.nostr.base.Kinds;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.relay.NostrRelayPublisher;
import org.tbk.nostr.relay.NostrSupport;
import org.tbk.nostr.relay.interceptor.ValidatingEventInterceptor;
import org.tbk.nostr.util.MoreKinds;

import java.time.Duration;
import java.util.function.Consumer;
import java.util.function.Function;

import static java.util.Objects.requireNonNull;

/**
 * Publishes valid events by handing them to a function that stores them and passes them on to subscribers.
 */
@RequiredArgsConstructor
public final class SimpleNostrRelayPublisher implements NostrRelayPublisher {
    private static final Duration TIMEOUT = Duration.ofSeconds(60);

    @NonNull
    private final ValidatingEventInterceptor validation;

    @NonNull
    private final Function<Event, OkResponse> acceptor;

    /**
     * Works with any {@link NostrSupport}: subscribers get events at once, also within a transaction.
     */
    public SimpleNostrRelayPublisher(ValidatingEventInterceptor validation, NostrSupport support, Consumer<Event> subscribers) {
        this(validation, storeAndPassOn(requireNonNull(support), requireNonNull(subscribers)));
    }

    @Override
    public OkResponse publish(Event event) {
        if (event.getKind() == Kinds.kindClientAuthentication.getValue()) {
            return refused(event, "invalid: Authentication events cannot be published.");
        }
        return validation.validate(event)
                .map(error -> refused(event, error))
                .orElseGet(() -> acceptor.apply(event));
    }

    private static Function<Event, OkResponse> storeAndPassOn(NostrSupport support, Consumer<Event> subscribers) {
        return event -> {
            OkResponse ok = MoreKinds.isEphemeral(event.getKind())
                    ? OkResponse.newBuilder().setEventId(event.getId()).setSuccess(true).build()
                    : support.createEvent(event).blockOptional(TIMEOUT)
                    .orElseThrow(() -> new IllegalStateException("No answer to 'createEvent'"));
            // requests to vanish are applied, not served
            if (ok.getSuccess() && !ok.getMessage().startsWith("duplicate:") && event.getKind() != Kinds.kindRequestToVanish.getValue()) {
                subscribers.accept(event);
            }
            return ok;
        };
    }

    private static OkResponse refused(Event event, String message) {
        return OkResponse.newBuilder()
                .setEventId(event.getId())
                .setSuccess(false)
                .setMessage(message)
                .build();
    }
}
