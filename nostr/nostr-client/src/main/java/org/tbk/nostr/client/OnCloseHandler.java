package org.tbk.nostr.client;

import org.springframework.web.socket.CloseStatus;

import java.time.Duration;

/**
 * Invoked when the connection to the relay is lost, i.e. the connection has been fully set up (connected and
 * resubscribed) and is closed by the relay or the network. It is not invoked for a connection closed by the client, or
 * for a connection lost while being set up by {@link NostrClientService#reconnect(Duration)}: that attempt fails
 * instead, i.e. a handler reconnecting must retry failed attempts (like {@link ReconnectOnClose}).
 */
public interface OnCloseHandler {

    void doOnClose(NostrClientService service, CloseStatus closeStatus);
}
