package org.tbk.nostr.relay.utils;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.server.RequestPath;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

/**
 * Matches requests by their path within the application, as Spring MVC does: {@code /relay} and {@code /relay/} are
 * different paths.
 */
public final class RequestPathMatcher {
    private final PathPattern path;

    public RequestPathMatcher(String path) {
        this.path = PathPatternParser.defaultInstance.parse(path);
    }

    public boolean matches(HttpServletRequest request) {
        try {
            return path.matches(RequestPath.parse(request.getRequestURI(), request.getContextPath()).pathWithinApplication());
        } catch (IllegalArgumentException e) {
            // e.g. invalid escape sequences: not for the relay
            return false;
        }
    }
}
