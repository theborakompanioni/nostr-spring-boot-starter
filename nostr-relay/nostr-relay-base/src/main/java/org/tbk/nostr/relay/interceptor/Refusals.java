package org.tbk.nostr.relay.interceptor;

import com.google.protobuf.ByteString;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.relay.NostrRequestContext;

/**
 * Refuses requests with the response their type requires: {@code OK} for {@code EVENT} and {@code AUTH},
 * {@code CLOSED} for {@code REQ} and {@code COUNT}, {@code NOTICE} for unknown messages.
 */
public final class Refusals {

    /**
     * The message if handling a request failed unexpectedly.
     */
    public static final String INTERNAL_ERROR = "error: Internal error.";

    private Refusals() {
        throw new UnsupportedOperationException();
    }

    /**
     * Adds the refusal to the context.
     *
     * @param message the reason, with a machine-readable prefix (e.g. {@code blocked:})
     * @return always {@code false}, to be returned by {@link RequestHandlerInterceptor#preHandle}
     * @throws IllegalArgumentException on {@code CLOSE}: it is not answered (NIP-01)
     */
    public static boolean refuse(NostrRequestContext context, Request request, String message) {
        context.add(switch (request.getKindCase()) {
            case EVENT -> ok(request.getEvent().getEvent().getId(), message);
            case AUTH -> ok(request.getAuth().getEvent().getId(), message);
            case REQ -> closed(request.getReq().getId(), message);
            case COUNT -> closed(request.getCount().getId(), message);
            case CLOSE -> throw new IllegalArgumentException("CLOSE messages cannot be refused.");
            case UNKNOWN, KIND_NOT_SET -> Response.newBuilder()
                    .setNotice(NoticeResponse.newBuilder()
                            .setMessage(message)
                            .build())
                    .build();
        });
        return false;
    }

    private static Response ok(ByteString eventId, String message) {
        return Response.newBuilder()
                .setOk(OkResponse.newBuilder()
                        .setEventId(eventId)
                        .setSuccess(false)
                        .setMessage(message)
                        .build())
                .build();
    }

    private static Response closed(String subscriptionId, String message) {
        return Response.newBuilder()
                .setClosed(ClosedResponse.newBuilder()
                        .setSubscriptionId(subscriptionId)
                        .setMessage(message)
                        .build())
                .build();
    }
}
