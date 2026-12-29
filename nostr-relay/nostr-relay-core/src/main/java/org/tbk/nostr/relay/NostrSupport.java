package org.tbk.nostr.relay;

import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.OkResponse;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.Collection;

public interface NostrSupport {
    
    Mono<OkResponse> createEvent(Event event);

    /**
     * Returns the events matching any of the filters, newest first.
     */
    Flux<Event> findAll(Collection<Filter> filters);
}
