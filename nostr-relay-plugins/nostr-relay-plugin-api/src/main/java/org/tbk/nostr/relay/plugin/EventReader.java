package org.tbk.nostr.relay.plugin;

import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;

import java.util.List;

/**
 * Reads stored events. Provided by the relay.
 */
@Experimental
public interface EventReader {

    /**
     * Returns matching events, newest first, but never more than the store returns for a filter: ask in batches, or go on
     * with {@code until}.
     */
    List<Event> find(Filter filter);
}
