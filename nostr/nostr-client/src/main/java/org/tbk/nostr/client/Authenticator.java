package org.tbk.nostr.client;

import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.nips.Nip42;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.util.MoreEvents;
import reactor.core.publisher.Mono;

/**
 * Answers the {@code AUTH} challenge of a relay (NIP-42), see
 * {@link SimpleNostrClientService.Builder#authenticator(Authenticator)}.
 */
@FunctionalInterface
public interface Authenticator {

    /**
     * @return the signed {@code AUTH} event (kind 22242) answering the challenge, or empty to decline
     */
    Mono<Event> authenticate(String challenge, RelayUri relayUri);

    /**
     * Answers every challenge with an event signed by the signer.
     */
    static Authenticator of(Signer signer) {
        return (challenge, relayUri) -> Mono.fromSupplier(() ->
                MoreEvents.finalize(signer, Nip42.createAuthEvent(signer.getPublicKey(), challenge, relayUri)));
    }
}
