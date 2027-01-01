package org.tbk.nostr.relay.config;

import org.springframework.core.env.Environment;

/**
 * Places the filters of the relay before or after the filter of Spring Security.
 */
public final class RelayFilterOrder {
    // as SecurityFilterProperties.DEFAULT_FILTER_ORDER: Spring Security is optional
    private static final int DEFAULT_SECURITY_ORDER = -100;

    private RelayFilterOrder() {
        throw new UnsupportedOperationException();
    }

    public static int of(NostrRelayProperties properties, Environment environment) {
        int security = environment.getProperty("spring.security.filter.order", Integer.class, DEFAULT_SECURITY_ORDER);
        return properties.isPublicAccess() ? security - 1 : security + 1;
    }
}
