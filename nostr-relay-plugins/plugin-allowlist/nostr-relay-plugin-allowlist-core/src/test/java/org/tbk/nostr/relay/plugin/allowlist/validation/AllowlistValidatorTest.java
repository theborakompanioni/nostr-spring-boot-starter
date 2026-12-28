package org.tbk.nostr.relay.plugin.allowlist.validation;

import com.google.protobuf.ByteString;
import fr.acinq.bitcoin.XonlyPublicKey;
import org.junit.jupiter.api.Test;
import org.springframework.validation.BindException;
import org.springframework.validation.ValidationUtils;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.relay.plugin.allowlist.StaticAllowlist;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;

class AllowlistValidatorTest {
    private static final XonlyPublicKey LISTED = SimpleSigner.random().getPublicKey();
    private static final XonlyPublicKey OTHER = SimpleSigner.random().getPublicKey();

    private final AtomicInteger lookups = new AtomicInteger();

    private Predicate<XonlyPublicKey> hasEvents(boolean result) {
        return pubkey -> {
            lookups.incrementAndGet();
            return result;
        };
    }

    private static Event event(XonlyPublicKey author, int kind) {
        return Event.newBuilder()
                .setPubkey(ByteString.copyFrom(author.value.toByteArray()))
                .setKind(kind)
                .build();
    }

    private static String error(AllowlistValidator validator, Event event) {
        BindException errors = new BindException(event, "event");
        ValidationUtils.invokeValidator(validator, event, errors);
        return errors.hasErrors() ? errors.getAllErrors().getFirst().getDefaultMessage() : null;
    }

    private AllowlistValidator validator(boolean hasEvents) {
        return new AllowlistValidator(new StaticAllowlist(List.of(LISTED)), hasEvents(hasEvents));
    }

    @Test
    void itShouldAcceptListedAuthor() {
        assertThat(error(validator(false), event(LISTED, 1)), is(nullValue()));
    }

    @Test
    void itShouldRefuseAuthorNotOnTheList() {
        assertThat(error(validator(true), event(OTHER, 1)), is("blocked: pubkey is not allowed."));
    }

    @Test
    void itShouldAcceptVanishOfAuthorWithEvents() {
        assertThat(error(validator(true), event(OTHER, 62)), is(nullValue()));
        assertThat(lookups.get(), is(1));
    }

    @Test
    void itShouldRefuseVanishOfAuthorWithoutEvents() {
        assertThat(error(validator(false), event(OTHER, 62)), is("blocked: pubkey is not allowed."));
    }

    @Test
    void itShouldNotLookUpEventsForOtherKinds() {
        error(validator(true), event(OTHER, 1));
        error(validator(true), event(OTHER, 5));
        error(validator(true), event(OTHER, 22242));
        assertThat(lookups.get(), is(0));
    }

    @Test
    void itShouldNotLookUpEventsForListedAuthors() {
        assertThat(error(validator(false), event(LISTED, 62)), is(nullValue()));
        assertThat(lookups.get(), is(0));
    }
}
