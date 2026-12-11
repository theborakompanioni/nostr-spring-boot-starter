package org.tbk.nostr.relay.handler;

import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.NostrSupport;

import java.util.Iterator;
import java.util.List;
import java.util.stream.Stream;

/**
 * Sends the stored events matching the filters of a {@code REQ} message, followed by {@code EOSE}.
 *
 * <p>Filters with a {@code limit} of zero are skipped: NIP-01 forbids returning stored events for them
 * (they are still part of the subscription, i.e. they match live events). See
 * {@link org.tbk.nostr.relay.request.NostrRequestReader} for how filters are normalized.
 *
 * <p>If the stored events cannot be fetched, the subscription is ended with a {@code CLOSED} message.
 */
@Slf4j
@RequiredArgsConstructor
public class DefaultReqRequestHandler implements ReqRequestHandler {

    @NonNull
    private final NostrSupport support;

    @Override
    public void handleReqMessage(NostrRequestContext context, ReqRequest req) {
        try {
            handleInternal(context, req);
        } catch (Exception e) {
            log.warn("Error while handling REQ message: {}", e.getMessage());

            context.add(Response.newBuilder()
                    .setClosed(ClosedResponse.newBuilder()
                            .setSubscriptionId(req.getId())
                            .setMessage("error: Internal error.")
                            .build())
                    .build());
        }
    }

    private void handleInternal(NostrRequestContext context, ReqRequest req) {
        List<Filter> filters = req.getFiltersList().stream()
                .filter(it -> !it.hasLimit() || it.getLimit() > 0)
                .toList();

        if (!filters.isEmpty()) {
            // stream the events (instead of collecting them first), so that not all of them must be held in memory
            try (Stream<Event> events = support.findAll(filters).toStream()) {
                Iterator<Event> iterator = events.iterator();
                while (iterator.hasNext()) {
                    boolean added = context.add(Response.newBuilder().setEvent(EventResponse.newBuilder()
                                    .setSubscriptionId(req.getId())
                                    .setEvent(iterator.next())
                                    .build())
                            .build());
                    if (!added) {
                        // the session is closed: do not fetch (and serialize) the remaining events
                        log.debug("Stop sending stored events of subscription '{}': session is closed", req.getId());
                        return;
                    }
                }
            }
        }

        context.add(Response.newBuilder()
                .setEose(EoseResponse.newBuilder()
                        .setSubscriptionId(req.getId())
                        .build())
                .build());
    }
}
