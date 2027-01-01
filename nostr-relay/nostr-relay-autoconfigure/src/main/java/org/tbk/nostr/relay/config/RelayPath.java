package org.tbk.nostr.relay.config;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletPath;

/**
 * The path of the relay, as seen by filters: within the path of the dispatcher servlet, as other paths of Spring MVC.
 */
public final class RelayPath {

    private RelayPath() {
        throw new UnsupportedOperationException();
    }

    public static String of(NostrRelayProperties properties, ObjectProvider<DispatcherServletPath> servlet) {
        return servlet.getIfAvailable(() -> () -> "/").getRelativePath(properties.getWebsocketPath());
    }
}
