package org.tbk.nostr.relay.validation;

import org.springframework.validation.Errors;
import org.tbk.nostr.base.Kinds;
import org.tbk.nostr.proto.Event;

/**
 * Refuses requests to vanish (NIP-62, kind 62).
 *
 * <p>For relays not supporting them: an accepted request would tell its author that the events are deleted.
 */
public class VanishRequestUnsupportedValidator implements EventValidator {
    @Override
    public void validateEvent(Event event, Errors errors) {
        if (event.getKind() == Kinds.kindRequestToVanish.getValue()) {
            errors.rejectValue("kind", "nip62.unsupported", "blocked: Requests to vanish (NIP-62) are not supported.");
        }
    }
}
