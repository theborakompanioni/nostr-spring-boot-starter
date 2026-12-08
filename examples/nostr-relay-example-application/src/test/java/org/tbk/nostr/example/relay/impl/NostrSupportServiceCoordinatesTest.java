package org.tbk.nostr.example.relay.impl;

import org.junit.jupiter.api.Test;
import org.tbk.nostr.base.EventUri;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.nips.Nip9;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.util.MoreEvents;
import org.tbk.nostr.util.MoreTags;

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

class NostrSupportServiceCoordinatesTest {

    private final Signer signer = SimpleSigner.random();

    private final String pubkeyHex = signer.getPublicKey().value.toHex();

    @Test
    void itShouldReturnNoCoordinatesForRegularEvents() {
        Event event = MoreEvents.createFinalizedTextNote(signer, "GM");
        assertThat(NostrSupportService.coordinates(event), is(empty()));
    }

    @Test
    void itShouldReturnCoordinatesOfReplaceableEvents() {
        Event event = MoreEvents.finalize(signer, Nip1.createReplaceableEvent(signer.getPublicKey(), "replaceable"));
        assertThat(NostrSupportService.coordinates(event), contains(
                "%d:%s".formatted(event.getKind(), pubkeyHex),
                "%d:%s:".formatted(event.getKind(), pubkeyHex)
        ));
    }

    @Test
    void itShouldReturnCoordinatesOfAddressableEvents() {
        Event event = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "addressable", "my-id"));
        assertThat(NostrSupportService.coordinates(event), contains("%d:%s:my-id".formatted(event.getKind(), pubkeyHex)));
    }

    @Test
    void itShouldUseEmptyIdentifierForAddressableEventsWithoutDTagValue() {
        Event event = MoreEvents.finalize(signer, Nip1.createEvent(signer.getPublicKey(), "addressable", 30_000)
                .addTags(MoreTags.named("d")));
        assertThat(NostrSupportService.coordinates(event), contains("30000:%s:".formatted(pubkeyHex)));
    }

    /**
     * The coordinates must match the "a" tags of deletion events created by clients (here: the library itself).
     */
    @Test
    void itShouldMatchATagsOfDeletionEvents() {
        Event addressable = MoreEvents.finalize(signer, Nip1.createAddressableEvent(signer.getPublicKey(), "addressable", "my-id"));
        Event addressableDeletion = MoreEvents.finalize(signer, Nip9.createDeletionEventForAddressableEvent(signer.getPublicKey(), addressable.getKind(), "my-id"));
        assertThat(NostrSupportService.coordinates(addressable), hasItem(firstATagValue(addressableDeletion)));

        Event replaceable = MoreEvents.finalize(signer, Nip1.createReplaceableEvent(signer.getPublicKey(), "replaceable"));
        Event replaceableDeletion = MoreEvents.finalize(signer, Nip9.createDeletionEventForReplaceableEvent(signer.getPublicKey(), replaceable.getKind()));
        assertThat(NostrSupportService.coordinates(replaceable), hasItem(firstATagValue(replaceableDeletion)));

        assertThat(EventUri.isValidEventUriString(NostrSupportService.coordinates(addressable).getFirst()), is(true));
    }

    private static String firstATagValue(Event event) {
        List<String> values = MoreTags.findByName(event, "a").stream()
                .map(it -> it.getValues(0))
                .toList();
        assertThat(values, hasSize(1));
        return values.getFirst();
    }
}
