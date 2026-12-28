package org.tbk.nostr.relay.plugin.allowlist.validation;

import fr.acinq.bitcoin.XonlyPublicKey;
import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.springframework.validation.Errors;
import org.tbk.nostr.base.Kinds;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.relay.plugin.allowlist.Allowlist;
import org.tbk.nostr.relay.validation.EventValidator;
import org.tbk.nostr.util.MorePublicKeys;

import java.util.function.Predicate;

/**
 * Refuses events of authors not on the list. A request to vanish (NIP-62) passes if its author has events here.
 */
@RequiredArgsConstructor
public class AllowlistValidator implements EventValidator {
    @NonNull
    private final Allowlist allowlist;

    @NonNull
    private final Predicate<XonlyPublicKey> hasEvents;

    @Override
    public void validateEvent(Event target, Errors errors) {
        XonlyPublicKey pubkey = MorePublicKeys.fromEvent(target);
        if (allowlist.isAllowed(pubkey)) {
            return;
        }
        if (target.getKind() == Kinds.kindRequestToVanish.getValue() && hasEvents.test(pubkey)) {
            return;
        }
        errors.rejectValue("pubkey", "event.pubkey.blocked", "blocked: pubkey is not allowed.");
    }
}
