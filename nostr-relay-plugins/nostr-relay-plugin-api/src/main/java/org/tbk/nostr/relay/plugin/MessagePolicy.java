package org.tbk.nostr.relay.plugin;

/**
 * Decides whether a message is handled at all, e.g. to limit how many a client may send. All policies must accept: the
 * first refusal is the answer.
 *
 * <p>Called concurrently for every message, before events are validated, and also for messages that cannot be read: it
 * must be fast, and must not query the application's datasource. A policy that throws refuses the message.
 * {@link MessageType#CLOSE} is never refused.
 *
 * <p>Rules on who may publish what belong in a {@link PublishPolicy}: refusing {@link MessageType#EVENT} here also
 * refuses commands and requests to vanish.
 */
@Experimental
public interface MessagePolicy {

    Decision check(MessageRequest request);
}
