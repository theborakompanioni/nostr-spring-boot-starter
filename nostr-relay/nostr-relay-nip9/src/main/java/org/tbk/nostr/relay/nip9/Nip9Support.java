package org.tbk.nostr.relay.nip9;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.base.EventUri;
import org.tbk.nostr.proto.Event;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.Collection;

public interface Nip9Support {

    /**
     * Deletes the events with the given ids of the given author. Deletion events (kind 5) must not be deleted
     * (NIP-09: "Publishing a deletion request event against a deletion request has no effect.").
     */
    Mono<Void> deleteAllByEventIds(XonlyPublicKey author, Collection<EventId> deletableEventIds);

    /**
     * Deletes all versions of the replaceable/addressable events with the given coordinates of the given author,
     * that have been created before (or at) the given instant (NIP-09: "relays SHOULD delete all versions of the
     * replaceable event up to the created_at timestamp of the deletion request event").
     */
    Mono<Void> deleteAllByEventUris(XonlyPublicKey author, Collection<EventUri> deletableEventUris, Instant createdBeforeInclusive);

    /**
     * Returns whether a deletion event of the given author references the given event, i.e. whether the event has
     * been deleted (and must not be accepted and passed on again).
     */
    Mono<Boolean> hasDeletionEvent(XonlyPublicKey author, Event event);
}
