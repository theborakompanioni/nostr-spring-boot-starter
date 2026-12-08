package org.tbk.nostr.relay.handler;

import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.EventRequest;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.NostrSupport;
import org.tbk.nostr.base.Kinds;
import org.tbk.nostr.util.MoreKinds;

import java.time.Duration;

/**
 * Stores events via {@link NostrSupport#createEvent(Event)} and responds with an {@code OK} message.
 *
 * <p>Ephemeral events (NIP-01: "not expected to be stored by relays") are not stored, but accepted and passed on
 * to matching subscriptions. Authentication events (kind 22242) are rejected: they must not be broadcast (NIP-42).
 */
@Slf4j
@RequiredArgsConstructor
public class DefaultEventRequestHandler implements EventRequestHandler {

    @NonNull
    private final NostrSupport support;

    @Override
    public void handleEventMessage(NostrRequestContext context, EventRequest eventRequest) {
        Event event = eventRequest.getEvent();

        OkResponse.Builder okBuilder = OkResponse.newBuilder()
                .setEventId(event.getId())
                .setSuccess(false);

        if (event.getKind() == Kinds.kindClientAuthentication.getValue()) {
            // NIP-42: "Relays MUST exclude kind: 22242 events from being broadcasted to any client."
            context.add(Response.newBuilder()
                    .setOk(okBuilder.setMessage("invalid: Authentication events must be sent with AUTH messages.").build())
                    .build());
            return;
        }

        try {
            OkResponse ok = MoreKinds.isEphemeral(event.getKind()) ? OkResponse.newBuilder()
                    .setEventId(event.getId())
                    .setSuccess(true)
                    .build() : support.createEvent(event)
                    .blockOptional(Duration.ofSeconds(60))
                    .orElseThrow(() -> new IllegalStateException("Timeout during invocation of 'createEvent'."));

            okBuilder.mergeFrom(ok);

            // duplicates have already been handled (and passed on to subscribers) before
            boolean isDuplicate = ok.getMessage().startsWith("duplicate:");
            if (ok.getSuccess() && !isDuplicate) {
                context.setHandledEvent(event);
            }
        } catch (Exception e) {
            if (log.isWarnEnabled()) {
                log.warn("Unhandled error while creating event: {}", e.getMessage());
            }
            okBuilder.setMessage("error: Unknown reason.");
        }

        context.add(Response.newBuilder()
                .setOk(okBuilder.build())
                .build());
    }
}
