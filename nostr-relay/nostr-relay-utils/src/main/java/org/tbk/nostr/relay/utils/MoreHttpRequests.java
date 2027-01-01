package org.tbk.nostr.relay.utils;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;

import java.util.Enumeration;
import java.util.function.Predicate;

public final class MoreHttpRequests {

    private MoreHttpRequests() {
        throw new UnsupportedOperationException();
    }

    public static boolean isWebSocketHandshakeRequest(HttpServletRequest request) {
        return HttpMethod.GET.name().equals(request.getMethod())
               && headerMatches(request, HttpHeaders.UPGRADE, "websocket"::equalsIgnoreCase);
    }

    public static boolean headerMatches(HttpServletRequest request, String headerName, Predicate<String> matcher) {
        Enumeration<String> headerNames = request.getHeaderNames();
        if (headerNames != null) {
            while (headerNames.hasMoreElements()) {
                if (headerName.equalsIgnoreCase(headerNames.nextElement())) {
                    Enumeration<String> acceptHeaderValues = request.getHeaders(headerName);
                    while (acceptHeaderValues.hasMoreElements()) {
                        if (matcher.test(acceptHeaderValues.nextElement())) {
                            return true;
                        }
                    }
                }
            }
        }

        return false;
    }
}
