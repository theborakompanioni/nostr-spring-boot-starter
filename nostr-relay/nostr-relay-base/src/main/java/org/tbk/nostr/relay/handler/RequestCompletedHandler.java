package org.tbk.nostr.relay.handler;

import org.tbk.nostr.relay.NostrRequestContext;

public interface RequestCompletedHandler {
    /**
     * Invoked after a message from a client has been processed completely: after it has been handled successfully,
     * after it has been refused by an interceptor, after an error occurred while handling it, and after it could not
     * be read at all. Responses added to the context are sent after all handlers have been invoked.
     *
     * <p>E.g. subscriptions refused or ended with a {@code CLOSED} message while processing the message
     * (see {@link NostrRequestContext#getClosedSubscriptionIds()}) must not stay active.
     *
     * @param context the context of the processed message
     * @throws Exception this method can handle or propagate exceptions
     */
    void afterRequestCompleted(NostrRequestContext context) throws Exception;
}
