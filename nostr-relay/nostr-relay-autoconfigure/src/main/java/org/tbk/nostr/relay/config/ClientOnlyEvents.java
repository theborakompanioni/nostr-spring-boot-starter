package org.tbk.nostr.relay.config;

import org.tbk.nostr.proto.Event;

import java.util.function.Predicate;

/**
 * Events that take more than storing them, which is only done for events of clients.
 *
 * @param what   what would be left out, e.g. {@code deletion requests}
 * @param events the events concerned
 */
public record ClientOnlyEvents(String what, Predicate<Event> events) {
}
