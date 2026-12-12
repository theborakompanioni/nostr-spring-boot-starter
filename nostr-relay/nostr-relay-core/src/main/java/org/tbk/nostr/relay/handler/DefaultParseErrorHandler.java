package org.tbk.nostr.relay.handler;

import com.google.protobuf.ByteString;
import org.springframework.web.socket.TextMessage;
import org.tbk.nostr.proto.ClosedResponse;
import org.tbk.nostr.proto.NoticeResponse;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.request.InvalidRequestException;

/**
 * Responds to messages that cannot be read: with a {@code CLOSED} message for {@code REQ} and {@code COUNT} messages
 * with a readable subscription id (NIP-01: "CLOSED messages MUST be sent in response to a REQ when the relay refuses
 * to fulfill it"), with an {@code OK} message for {@code EVENT} and {@code AUTH} messages with a readable event id, with a
 * {@code NOTICE} otherwise.
 */
public class DefaultParseErrorHandler implements ParseErrorHandler {

    @Override
    public void handleParseError(NostrRequestContext context, TextMessage message, Exception e) {
        if (e instanceof InvalidRequestException ire && ire.getSubscriptionId().isPresent()) {
            context.add(Response.newBuilder()
                    .setClosed(ClosedResponse.newBuilder()
                            .setSubscriptionId(ire.getSubscriptionId().get())
                            .setMessage(ire.getMessage())
                            .build())
                    .build());
            return;
        }

        if (e instanceof InvalidRequestException ire && ire.getEventId().isPresent()) {
            context.add(Response.newBuilder()
                    .setOk(OkResponse.newBuilder()
                            .setEventId(ByteString.fromHex(ire.getEventId().get()))
                            .setSuccess(false)
                            .setMessage(ire.getMessage())
                            .build())
                    .build());
            return;
        }

        String errorMessage = e instanceof InvalidRequestException ? e.getMessage() : "Error while parsing message: %s".formatted(e.getMessage());
        context.add(Response.newBuilder()
                .setNotice(NoticeResponse.newBuilder()
                        .setMessage(errorMessage)
                        .build())
                .build());
    }
}
