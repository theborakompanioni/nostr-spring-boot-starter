package org.tbk.nostr.client;

import org.tbk.nostr.base.SubscriptionId;
import org.tbk.nostr.proto.Response;

import java.util.Optional;

final class MoreResponses {

    private MoreResponses() {
        throw new UnsupportedOperationException();
    }

    /**
     * @return the subscription id of the response, empty if it has none or if it is invalid
     */
    static Optional<SubscriptionId> subscriptionId(Response response) {
        String id = switch (response.getKindCase()) {
            case EVENT -> response.getEvent().getSubscriptionId();
            case EOSE -> response.getEose().getSubscriptionId();
            case CLOSED -> response.getClosed().getSubscriptionId();
            case COUNT -> response.getCount().getSubscriptionId();
            default -> null;
        };
        try {
            return Optional.ofNullable(id).map(SubscriptionId::of);
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
