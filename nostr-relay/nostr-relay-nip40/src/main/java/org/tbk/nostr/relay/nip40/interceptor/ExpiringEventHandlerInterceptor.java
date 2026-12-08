package org.tbk.nostr.relay.nip40.interceptor;

import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.nips.Nip40;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.interceptor.RequestHandlerInterceptor;
import org.tbk.nostr.relay.nip40.Nip40Support;
import org.tbk.nostr.util.MoreKinds;

import java.time.Duration;

/**
 * Marks stored events with an expiration tag (NIP-40) as expiring, before the {@code OK} response is sent.
 *
 * <p>Note: The event has already been stored (and acknowledged) when this interceptor is invoked: if marking the
 * event fails, it will not expire. Implementations should store the expiration together with the event (atomically)
 * when creating it - {@link Nip40Support#markExpiresAt} is expected to be idempotent.
 */
@Slf4j
@RequiredArgsConstructor
public class ExpiringEventHandlerInterceptor implements RequestHandlerInterceptor {

    @NonNull
    private final Nip40Support support;

    @Override
    public void postHandle(NostrRequestContext context, Request request) {
        if (request.getKindCase() == Request.KindCase.EVENT) {
            context.getHandledEvent()
                    // ephemeral events are not stored
                    .filter(it -> !MoreKinds.isEphemeral(it.getKind()))
                    .ifPresent(this::handleEvent);
        }
    }

    private void handleEvent(Event event) {
        Nip40.findExpiration(event).ifPresent(expiresAt -> {
            try {
                support.markExpiresAt(EventId.of(event), expiresAt.instant()).block(Duration.ofSeconds(60));
                log.debug("Successfully marked event {} as expiring.", event.getId());
            } catch (Exception e) {
                log.warn("Error while marking event {} as expiring: {}", event.getId(), e.getMessage());
            }
        });
    }
}
