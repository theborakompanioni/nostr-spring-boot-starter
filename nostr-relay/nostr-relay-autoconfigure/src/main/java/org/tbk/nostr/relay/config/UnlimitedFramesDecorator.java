package org.tbk.nostr.relay.config;

import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.adapter.NativeWebSocketSession;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;

/**
 * Jetty closes sessions receiving messages longer than its buffer, although they are received in fragments. The relay
 * limits messages itself, and answers the client.
 */
final class UnlimitedFramesDecorator extends WebSocketHandlerDecorator {

    UnlimitedFramesDecorator(WebSocketHandler delegate) {
        super(delegate);
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        // other web servers would allocate the buffer
        if (session instanceof NativeWebSocketSession nativeSession
            && nativeSession.getNativeSession().getClass().getName().startsWith("org.eclipse.jetty.")) {
            session.setTextMessageSizeLimit(Integer.MAX_VALUE);
        }
        super.afterConnectionEstablished(session);
    }
}
