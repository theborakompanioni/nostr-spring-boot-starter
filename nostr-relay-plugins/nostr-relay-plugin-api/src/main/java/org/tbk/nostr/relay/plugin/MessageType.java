package org.tbk.nostr.relay.plugin;

/**
 * The type of a message. Types may be added: do not switch over them exhaustively.
 */
@Experimental
public enum MessageType {
    EVENT,
    REQ,
    COUNT,
    CLOSE,
    AUTH,
    /**
     * A message of a type the relay does not know.
     */
    UNKNOWN,
    /**
     * A message that cannot be read.
     */
    INVALID
}
