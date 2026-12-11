package org.tbk.nostr.relay.request;

import javax.annotation.Nullable;
import java.io.Serial;
import java.util.Optional;

/**
 * Thrown when a message from a client cannot be read or violates the protocol (e.g. a malformed filter).
 *
 * <p>Carries the subscription id (of {@code REQ} and {@code COUNT} messages) or the event id (of {@code EVENT}
 * messages), if it could be read: NIP-01 requires a {@code CLOSED} response for refused {@code REQ} messages and
 * an {@code OK} response for every {@code EVENT} message.
 */
public class InvalidRequestException extends IllegalArgumentException {

    @Serial
    private static final long serialVersionUID = 1L;

    @Nullable
    private final String type;

    @Nullable
    private final String subscriptionId;

    @Nullable
    private final String eventId;

    public InvalidRequestException(String message, @Nullable String type, @Nullable String subscriptionId) {
        this(message, type, subscriptionId, null, null);
    }

    public InvalidRequestException(String message, @Nullable String type, @Nullable String subscriptionId, @Nullable Throwable cause) {
        this(message, type, subscriptionId, null, cause);
    }

    public InvalidRequestException(String message,
                                   @Nullable String type,
                                   @Nullable String subscriptionId,
                                   @Nullable String eventId,
                                   @Nullable Throwable cause) {
        super(message, cause);
        this.type = type;
        this.subscriptionId = subscriptionId;
        this.eventId = eventId;
    }

    /**
     * @return the type of the message, e.g. "REQ" or "COUNT", if it could be read
     */
    public Optional<String> getType() {
        return Optional.ofNullable(type);
    }

    /**
     * @return the subscription id of a {@code REQ} or {@code COUNT} message, if it could be read
     */
    public Optional<String> getSubscriptionId() {
        return Optional.ofNullable(subscriptionId);
    }

    /**
     * @return the (hex encoded) id of the event of an {@code EVENT} or {@code AUTH} message, if it could be read
     */
    public Optional<String> getEventId() {
        return Optional.ofNullable(eventId);
    }
}
