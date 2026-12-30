package org.tbk.nostr.client;

import lombok.Getter;
import org.tbk.nostr.base.SubscriptionId;
import org.tbk.nostr.proto.ClosedResponse;

/**
 * Signals that the relay closed a subscription ({@code CLOSED}), e.g. because it refused the {@code REQ} or {@code COUNT} request.
 */
@Getter
public class SubscriptionClosedException extends RuntimeException {

    private final SubscriptionId subscriptionId;

    /**
     * The reason given by the relay: a machine-readable prefix and a human-readable message, e.g.
     * {@code "auth-required: we only serve authenticated users"} (NIP-01).
     */
    private final String reason;

    public SubscriptionClosedException(SubscriptionId subscriptionId, String reason) {
        super("Subscription '%s' has been closed by the relay: %s".formatted(subscriptionId.getId(), reason));
        this.subscriptionId = subscriptionId;
        this.reason = reason;
    }

    static SubscriptionClosedException of(ClosedResponse closed) {
        return new SubscriptionClosedException(SubscriptionId.of(closed.getSubscriptionId()), closed.getMessage());
    }

    /**
     * @return the machine-readable prefix of the reason (e.g. {@code "auth-required"}, {@code "rate-limited"}), or
     *     an empty string if the reason has none
     */
    public String getPrefix() {
        int colon = reason.indexOf(':');
        return colon < 0 ? "" : reason.substring(0, colon);
    }
}
