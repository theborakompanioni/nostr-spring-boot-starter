package org.tbk.nostr.relay.interceptor;

import org.tbk.nostr.proto.Event;

/**
 * Names events that must be accepted whatever the status of their author, e.g. requests to vanish (NIP-62).
 *
 * <p>Interceptors refusing events of certain authors (see {@link InterceptorOrder#ACCESS_CONTROL}) let an event pass
 * if any exemption applies.
 */
@FunctionalInterface
public interface AccessControlExemption {

    boolean isExempt(Event event);
}
