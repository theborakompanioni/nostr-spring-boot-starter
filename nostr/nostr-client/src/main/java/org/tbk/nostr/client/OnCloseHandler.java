package org.tbk.nostr.client;

import org.springframework.web.socket.CloseStatus;

import java.time.Duration;

/**
 * Invoked when an established connection to the relay is lost (not when the client closes it). A connection lost
 * during {@link NostrClientService#reconnect(Duration)} fails that attempt instead: handlers must retry on error.
 */
public interface OnCloseHandler {

    void doOnClose(NostrClientService service, CloseStatus closeStatus);
}
