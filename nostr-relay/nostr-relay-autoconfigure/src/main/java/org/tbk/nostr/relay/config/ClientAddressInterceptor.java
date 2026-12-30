package org.tbk.nostr.relay.config;

import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.tbk.nostr.relay.support.plugin.ClientAddress;

import java.util.Map;

/**
 * Stores the address of the client in the session ({@link ClientAddress#SESSION_ATTRIBUTE}).
 */
final class ClientAddressInterceptor implements HandshakeInterceptor {

    @Override
    public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler wsHandler, Map<String, Object> attributes) {
        attributes.put(ClientAddress.SESSION_ATTRIBUTE, request.getRemoteAddress());
        return true;
    }

    @Override
    public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response, WebSocketHandler wsHandler, Exception exception) {
        // nothing to do
    }
}
