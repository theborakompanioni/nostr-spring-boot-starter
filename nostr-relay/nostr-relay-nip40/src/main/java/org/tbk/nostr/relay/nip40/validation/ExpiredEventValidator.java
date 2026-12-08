package org.tbk.nostr.relay.nip40.validation;

import org.springframework.validation.Errors;
import org.tbk.nostr.nips.Nip40;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.relay.validation.EventValidator;

import java.time.Clock;
import java.time.Instant;

import static java.util.Objects.requireNonNull;

/**
 * Rejects expired events (NIP-40: "Relays SHOULD drop any events that are published to them if they are expired.").
 */
public class ExpiredEventValidator implements EventValidator {

    private final Clock clock;

    public ExpiredEventValidator() {
        this(Clock.systemUTC());
    }

    public ExpiredEventValidator(Clock clock) {
        this.clock = requireNonNull(clock);
    }

    @Override
    public void validateEvent(Event event, Errors errors) {
        Instant now = clock.instant();
        Nip40.findExpiration(event)
                .filter(it -> !it.instant().isAfter(now))
                .ifPresent(it -> errors.rejectValue("tagsList", "nip40.expired", "Event has expired."));
    }
}
