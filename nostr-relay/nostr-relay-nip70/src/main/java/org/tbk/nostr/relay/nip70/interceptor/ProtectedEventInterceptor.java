package org.tbk.nostr.relay.nip70.interceptor;

import lombok.extern.slf4j.Slf4j;
import org.tbk.nostr.base.Kinds;
import org.tbk.nostr.nips.Nip70;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.proto.json.JsonReader;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.interceptor.RequestHandlerInterceptor;
import org.tbk.nostr.util.MorePublicKeys;

import java.util.Optional;

/**
 * Handles protected events (NIP-70).
 *
 * <ul>
 *     <li>If authentication (NIP-42) is not supported, protected events are rejected ("The default behavior of a
 *     relay MUST be to reject any event that contains ["-"].").</li>
 *     <li>Otherwise, protected events are only accepted if their author has been authenticated.</li>
 *     <li>Reposts (kind 6 and 16) embedding a protected event are rejected ("If a repost of a protected event embeds
 *     the event anyway, relays SHOULD summarily reject it.").</li>
 * </ul>
 */
@Slf4j
public class ProtectedEventInterceptor implements RequestHandlerInterceptor {

    private final boolean authenticationSupported;

    public ProtectedEventInterceptor() {
        this(false);
    }

    /**
     * @param authenticationSupported whether clients can authenticate (NIP-42)
     */
    public ProtectedEventInterceptor(boolean authenticationSupported) {
        this.authenticationSupported = authenticationSupported;
    }

    @Override
    public boolean preHandle(NostrRequestContext context, Request request) {
        if (request.getKindCase() == Request.KindCase.EVENT) {
            return handleEvent(context, request.getEvent().getEvent());
        }
        return true;
    }

    private boolean handleEvent(NostrRequestContext context, Event event) {
        if (Nip70.isProtectedEvent(event)) {
            return handleProtectedEvent(context, event);
        }
        if (isRepost(event) && embeddedEvent(event).filter(Nip70::isProtectedEvent).isPresent()) {
            return reject(context, event, "blocked: Reposts must not embed protected events.");
        }
        return true;
    }

    private boolean handleProtectedEvent(NostrRequestContext context, Event event) {
        if (!authenticationSupported) {
            return reject(context, event, "blocked: Protected events are not accepted.");
        }

        String author = MorePublicKeys.fromEvent(event).value.toHex();
        if (context.isAuthenticated(author)) {
            return true;
        }
        if (context.isAuthenticated()) {
            return reject(context, event, "restricted: This event may only be published by its author.");
        }
        return reject(context, event, "auth-required: This event may only be published by its author.");
    }

    private static boolean reject(NostrRequestContext context, Event event, String message) {
        context.add(Response.newBuilder()
                .setOk(OkResponse.newBuilder()
                        .setEventId(event.getId())
                        .setSuccess(false)
                        .setMessage(message)
                        .build())
                .build());
        return false;
    }

    private static boolean isRepost(Event event) {
        return event.getKind() == Kinds.kindRepost.getValue() || event.getKind() == Kinds.kindGenericRepost.getValue();
    }

    private static Optional<Event> embeddedEvent(Event event) {
        if (event.getContent().isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(JsonReader.fromJson(event.getContent(), Event.newBuilder()));
        } catch (Exception e) {
            return Optional.empty();
        }
    }
}
