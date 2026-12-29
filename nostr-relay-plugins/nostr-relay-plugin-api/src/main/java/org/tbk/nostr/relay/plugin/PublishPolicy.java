package org.tbk.nostr.relay.plugin;

/**
 * Decides whether an event may be published. All policies must accept: the first refusal is the answer.
 *
 * <p>Called concurrently for every valid event, also for duplicates: it must be fast. Answer from memory where possible:
 * it SHOULD NOT query the application's datasource, least of all on SQLite. If it does, keep queries short, with a
 * timeout. A policy that throws refuses the event.
 */
@Experimental
public interface PublishPolicy {

    Decision check(PublishRequest request);
}
