package org.tbk.nostr.relay.interceptor;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.socket.CloseStatus;
import org.tbk.nostr.base.SubscriptionId;
import org.tbk.nostr.proto.CloseRequest;
import org.tbk.nostr.proto.ReqRequest;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.NostrWebSocketSession;
import org.tbk.nostr.relay.SubscriptionSupport;
import org.tbk.nostr.relay.SubscriptionSupport.SessionSubscription;
import org.tbk.nostr.relay.SubscriptionSupport.SubscriptionKey;
import org.tbk.nostr.relay.handler.ConnectionClosedHandler;
import org.tbk.nostr.relay.handler.RequestCompletedHandler;

/**
 * Manages the subscriptions of clients: adds a subscription on {@code REQ}, and removes it on {@code CLOSE}, when it
 * has been ended with a {@code CLOSED} message, or when the connection is closed.
 *
 * <p>A subscription is added <em>before</em> the stored events are queried (in {@link #preHandle}), so that no event
 * stored in the meantime is missed. Hence, events matching the subscription might be sent before {@code EOSE} (and
 * an event might be sent twice: as stored and as live event) - clients are expected to deduplicate events by id.
 * This interceptor must be invoked after all other interceptors (it should have the lowest precedence): interceptors
 * refusing a {@code REQ} message must end the subscription with a {@code CLOSED} message (as required by NIP-01).
 */
@Slf4j
@RequiredArgsConstructor
public class SubscriptionInterceptor implements RequestHandlerInterceptor, ConnectionClosedHandler, RequestCompletedHandler {

    private final SubscriptionSupport support;

    @Override
    public void afterConnectionClosed(NostrWebSocketSession session, CloseStatus closeStatus) {
        support.removeAll(session.getSessionId());
    }

    /**
     * Removes all subscriptions that have been refused or ended with a {@code CLOSED} message while processing a
     * message - also when the message has been refused by an interceptor (i.e. {@link #postHandle} is not invoked)
     * or could not be read at all. NIP-01: a {@code REQ} with the id of an existing subscription replaces it,
     * i.e. a refused {@code REQ} must not leave a former subscription with the same id active.
     */
    @Override
    public void afterRequestCompleted(NostrRequestContext context) {
        NostrWebSocketSession.SessionId sessionId = context.getSession().getSessionId();
        for (String subscriptionId : context.getClosedSubscriptionIds()) {
            // refused subscription ids might be invalid (and hence cannot denote an existing subscription)
            if (!subscriptionId.isEmpty() && subscriptionId.length() <= 64) {
                support.remove(new SubscriptionKey(sessionId, SubscriptionId.of(subscriptionId)));
            }
        }
    }

    @Override
    public boolean preHandle(NostrRequestContext context, Request request) {
        if (request.getKindCase() == Request.KindCase.REQ) {
            handleReqMessage(context, request.getReq());
        }
        return true;
    }

    @Override
    public void postHandle(NostrRequestContext context, Request request) {
        if (request.getKindCase() == Request.KindCase.CLOSE) {
            handleCloseMessage(context, request.getClose());
        }
    }

    private void handleReqMessage(NostrRequestContext context, ReqRequest req) {
        NostrWebSocketSession.SessionId sessionId = context.getSession().getSessionId();
        if (log.isDebugEnabled()) {
            log.debug("Creating subscription '{}' on REQ command for session '{}'", req.getId(), sessionId);
        }

        SubscriptionId subscriptionId = SubscriptionId.of(req.getId());
        SubscriptionKey key = new SubscriptionKey(sessionId, subscriptionId);

        // if the subscription is ended while handling the request (e.g. on errors), it is removed again in
        // {@link #afterRequestCompleted}
        SessionSubscription sessionSubscription = new SessionSubscription(context.getSession(), req);

        support.add(key, sessionSubscription);
    }

    private void handleCloseMessage(NostrRequestContext context, CloseRequest close) {
        NostrWebSocketSession.SessionId sessionId = context.getSession().getSessionId();
        if (log.isDebugEnabled()) {
            log.debug("Closing subscription '{}' on CLOSE command for session '{}'", close.getId(), sessionId);
        }

        // invalid ids cannot denote an existing subscription (e.g. if the message has not been read by NostrRequestReader)
        if (close.getId().isEmpty() || close.getId().length() > 64) {
            return;
        }

        support.remove(new SubscriptionKey(sessionId, SubscriptionId.of(close.getId())));
    }
}
