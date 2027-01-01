package org.tbk.nostr.relay.interceptor;

import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.relay.NostrEventReceived;
import org.tbk.nostr.relay.NostrRequestContext;

/**
 * Tells the application about events received from clients, see {@link NostrEventReceived}.
 */
@Slf4j
@RequiredArgsConstructor
public class EventReceivedInterceptor implements RequestHandlerInterceptor {

    @NonNull
    private final ApplicationEventPublisher publisher;

    @Override
    public void postHandle(NostrRequestContext context, Request request) {
        context.getHandledEvent().ifPresent(event -> {
            try {
                publisher.publishEvent(new NostrEventReceived(event));
            } catch (RuntimeException e) {
                // the event has been accepted, whatever the application makes of it
                log.warn("The application failed to handle a received event", e);
            }
        });
    }
}
