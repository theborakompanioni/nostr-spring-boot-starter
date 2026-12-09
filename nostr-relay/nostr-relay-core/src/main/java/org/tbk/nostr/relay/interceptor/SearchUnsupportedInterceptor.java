package org.tbk.nostr.relay.interceptor;

import org.tbk.nostr.proto.ClosedResponse;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.relay.NostrRequestContext;

import java.util.List;

/**
 * Refuses {@code REQ} and {@code COUNT} messages containing a filter with a {@code search} query (NIP-50) with a
 * {@code CLOSED} message.
 *
 * <p>For relays not supporting search: ignoring the query would return events not matching it, i.e. clients could
 * not tell the results apart from actual search results. Not registered by default: relays not supporting search can
 * register it as bean, ordered before the {@link SubscriptionInterceptor} (e.g. with {@code @Order(15)}, after the
 * validation and the max filter count), and should not advertise NIP-50 in {@code supported_nips}.
 */
public class SearchUnsupportedInterceptor implements RequestHandlerInterceptor {

    @Override
    public boolean preHandle(NostrRequestContext context, Request request) {
        return switch (request.getKindCase()) {
            case REQ -> handle(context, request.getReq().getId(), request.getReq().getFiltersList());
            case COUNT -> handle(context, request.getCount().getId(), request.getCount().getFiltersList());
            default -> true;
        };
    }

    private boolean handle(NostrRequestContext context, String subscriptionId, List<Filter> filters) {
        if (filters.stream().allMatch(it -> it.getSearch().isEmpty())) {
            return true;
        }

        context.add(Response.newBuilder()
                .setClosed(ClosedResponse.newBuilder()
                        .setSubscriptionId(subscriptionId)
                        .setMessage("error: Search (NIP-50) is not supported.")
                        .build())
                .build());

        return false;
    }
}
