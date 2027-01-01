package org.tbk.nostr.relay.interceptor;

import org.springframework.core.Ordered;

/**
 * The order of the relay's interceptors: {@link RequestHandlerInterceptor#preHandle} is invoked in this order,
 * {@link RequestHandlerInterceptor#postHandle} in reverse.
 *
 * <p>Interceptors deciding who may do what (e.g. of plugins) use {@link #ACCESS_CONTROL}.
 */
public final class InterceptorOrder {
    /**
     * Refuses messages before they are validated, e.g. rate limits.
     */
    public static final int MESSAGE_POLICIES = -100;

    /**
     * Refuses malformed events: later interceptors only see events with a valid id and signature.
     */
    public static final int VALIDATION = 0;

    /**
     * Refuses requests with too many filters.
     */
    public static final int MAX_FILTER_COUNT = 10;

    /**
     * Asks clients to authenticate (NIP-42).
     */
    public static final int AUTHENTICATION = 100;

    /**
     * Decides who may do what: the authenticated keys of the client are known.
     */
    public static final int ACCESS_CONTROL = 150;

    /**
     * Refuses protected events of others (NIP-70).
     */
    public static final int PROTECTED_EVENTS = 200;

    /**
     * Passes commands to their plugin: they are neither stored nor passed on.
     */
    public static final int COMMANDS = 210;

    /**
     * Tells the application about received events in {@code postHandle}: after they have been passed on.
     */
    public static final int EVENT_RECEIVED = 240;

    /**
     * Passes events on to subscribers in {@code postHandle}: after the interceptors below, which might drop them.
     */
    public static final int EVENT_STREAM = 250;

    /**
     * Applies deletion requests (NIP-09).
     */
    public static final int DELETION = 300;

    /**
     * Keeps requests to vanish from subscribers (NIP-62).
     */
    public static final int VANISH = 350;

    /**
     * Removes replaced versions of replaceable and addressable events (NIP-01).
     */
    public static final int REPLACEABLE = 400;

    /**
     * Marks events as expiring (NIP-40).
     */
    public static final int EXPIRATION = 500;

    /**
     * Adds subscriptions: after all interceptors that might refuse them.
     */
    public static final int SUBSCRIPTION = Ordered.LOWEST_PRECEDENCE;

    private InterceptorOrder() {
        throw new UnsupportedOperationException();
    }
}
