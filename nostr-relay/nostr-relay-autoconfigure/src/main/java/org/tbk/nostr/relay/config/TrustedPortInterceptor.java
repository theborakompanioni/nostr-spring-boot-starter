package org.tbk.nostr.relay.config;

import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletRequestWrapper;
import lombok.RequiredArgsConstructor;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.tbk.nostr.relay.support.plugin.TrustedPort;

import java.net.InetAddress;
import java.util.Map;

/**
 * Marks sessions as trusted ({@link TrustedPort#SESSION_ATTRIBUTE}) if the client connected to the trusted port from a
 * loopback address. The address of the client may be one of a forwarded header: it can take trust away, but never give it.
 */
@RequiredArgsConstructor
final class TrustedPortInterceptor implements HandshakeInterceptor {

    private final int trustedPort;

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler wsHandler, Map<String, Object> attributes) {
        if (isOnTrustedPort(request) && isFromLoopback(request)) {
            attributes.put(TrustedPort.SESSION_ATTRIBUTE, true);
        } else {
            attributes.remove(TrustedPort.SESSION_ATTRIBUTE);
        }
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler wsHandler, Exception exception) {
        // nothing to do
    }

    /**
     * Asks the request of the web server: a filter may have wrapped it, to replace the local address with one of a
     * forwarded header.
     */
    private boolean isOnTrustedPort(ServerHttpRequest request) {
        if (!(request instanceof ServletServerHttpRequest servletRequest)) {
            return false;
        }
        ServletRequest unwrapped = servletRequest.getServletRequest();
        while (unwrapped instanceof ServletRequestWrapper wrapper) {
            unwrapped = wrapper.getRequest();
        }
        return unwrapped.getLocalPort() == trustedPort && TrustedPort.ADDRESS.equals(unwrapped.getLocalAddr());
    }

    private static boolean isFromLoopback(ServerHttpRequest request) {
        InetAddress address = request.getRemoteAddress().getAddress();
        return address != null && address.isLoopbackAddress();
    }
}
