package org.tbk.nostr.relay.nip40.validation;

import org.junit.jupiter.api.Test;
import org.springframework.validation.BindException;
import org.springframework.validation.Errors;
import org.springframework.validation.ValidationUtils;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.util.MoreEvents;
import org.tbk.nostr.util.MoreTags;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

class ExpiredEventValidatorTest {

    private static final SimpleSigner SIGNER = SimpleSigner.random();

    private static final Instant NOW = Instant.ofEpochSecond(1_700_000_000L);

    private final ExpiredEventValidator sut = new ExpiredEventValidator(Clock.fixed(NOW, ZoneOffset.UTC));

    private Errors validate(Event event) {
        BindException errors = new BindException(event, "event");
        ValidationUtils.invokeValidator(sut, event, errors);
        return errors;
    }

    private static Event withExpiration(String expiration) {
        return MoreEvents.finalize(SIGNER, Nip1.createTextNote(SIGNER.getPublicKey(), "GM")
                .addTags(MoreTags.named("expiration", expiration)));
    }

    @Test
    void itShouldRejectExpiredEvents() {
        Errors errors = validate(withExpiration(String.valueOf(NOW.getEpochSecond() - 1)));
        assertThat(errors.hasErrors(), is(true));
        assertThat(errors.getFieldError().getDefaultMessage(), is("Event has expired."));
    }

    @Test
    void itShouldRejectEventsExpiringNow() {
        assertThat(validate(withExpiration(String.valueOf(NOW.getEpochSecond()))).hasErrors(), is(true));
    }

    @Test
    void itShouldAcceptEventsExpiringInTheFuture() {
        assertThat(validate(withExpiration(String.valueOf(NOW.getEpochSecond() + 1))).hasErrors(), is(false));
    }

    @Test
    void itShouldAcceptEventsWithoutExpiration() {
        assertThat(validate(MoreEvents.createFinalizedTextNote(SIGNER, "GM")).hasErrors(), is(false));
    }

    @Test
    void itShouldIgnoreInvalidExpirations() {
        assertThat(validate(withExpiration(String.valueOf(Long.MAX_VALUE))).hasErrors(), is(false));
        assertThat(validate(withExpiration("invalid")).hasErrors(), is(false));
        assertThat(validate(withExpiration("-1")).hasErrors(), is(false));
    }
}
