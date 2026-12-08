package org.tbk.nostr.relay.nip9.validation;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.validation.BindException;
import org.springframework.validation.Errors;
import org.springframework.validation.FieldError;
import org.springframework.validation.ValidationUtils;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.base.Kinds;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.nips.Nip9;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.util.MoreEvents;
import org.tbk.nostr.util.MoreTags;

import java.util.List;
import java.util.Locale;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

class DeletionEventValidatorTest {

    private static final SimpleSigner SIGNER = SimpleSigner.random();

    private static final SimpleSigner OTHER_SIGNER = SimpleSigner.random();

    private final DeletionEventValidator sut = new DeletionEventValidator();

    private Errors validate(Event event) {
        BindException errors = new BindException(event, "event");
        ValidationUtils.invokeValidator(sut, event, errors);
        return errors;
    }

    private static List<String> errorCodes(Errors errors) {
        return errors.getFieldErrors().stream().map(FieldError::getCode).toList();
    }

    private static Event.Builder emptyDeletionEvent() {
        return Nip1.createEvent(SIGNER.getPublicKey(), "", Kinds.kindDeletion.getValue());
    }

    @Test
    void itShouldIgnoreNonDeletionEvents() {
        Event event = MoreEvents.createFinalizedTextNote(SIGNER, "GM");

        assertThat(validate(event).hasErrors(), is(false));
    }

    @Test
    void itShouldIgnoreNonDeletionEventsReferencingForeignEvents() {
        Event event = MoreEvents.finalize(SIGNER, Nip1.createTextNote(SIGNER.getPublicKey(), "GM")
                .addTags(MoreTags.a(30_000, OTHER_SIGNER.getPublicKey(), "foreign")));

        assertThat(validate(event).hasErrors(), is(false));
    }

    @Test
    void itShouldRejectDeletionEventWithoutTags() {
        Event event = MoreEvents.finalize(SIGNER, emptyDeletionEvent());

        Errors errors = validate(event);
        assertThat(errorCodes(errors), is(List.of("nip9.tags.invalid")));
        assertThat(errors.getFieldError().getField(), is("kind"));
        assertThat(new StaticMessageSource().getMessage(errors.getFieldError(), Locale.ROOT), is("Missing 'e' or 'a' tag."));
    }

    @Test
    void itShouldRejectDeletionEventWithOnlyUnrelatedTags() {
        Event event = MoreEvents.finalize(SIGNER, emptyDeletionEvent()
                .addTags(MoreTags.k(1))
                .addTags(MoreTags.p(SIGNER.getPublicKey())));

        assertThat(errorCodes(validate(event)), is(List.of("nip9.tags.invalid")));
    }

    @Test
    void itShouldAcceptDeletionEventWithETag() {
        Event deletable = MoreEvents.createFinalizedTextNote(SIGNER, "GM");
        Event event = MoreEvents.finalize(SIGNER, Nip9.createDeletionEventForEvent(deletable));

        assertThat(validate(event).hasErrors(), is(false));
    }

    @Test
    void itShouldAcceptDeletionEventWithMultipleETags() {
        Event event = MoreEvents.finalize(SIGNER, Nip9.createDeletionEvent(SIGNER.getPublicKey(),
                List.of(EventId.random(), EventId.random(), EventId.random())));

        assertThat(validate(event).hasErrors(), is(false));
    }

    @Test
    void itShouldNotCheckAuthorOfEventsReferencedByETag() {
        // ownership of `e` referenced events cannot be checked by the validator (it is enforced on deletion)
        Event foreign = MoreEvents.createFinalizedTextNote(OTHER_SIGNER, "GM");
        Event event = MoreEvents.finalize(SIGNER, emptyDeletionEvent().addTags(MoreTags.e(foreign)));

        assertThat(validate(event).hasErrors(), is(false));
    }

    @Test
    void itShouldAcceptDeletionEventWithOwnATag() {
        Event replaceable = MoreEvents.finalize(SIGNER, Nip1.createReplaceableEvent(SIGNER.getPublicKey(), "replaceable"));
        Event addressable = MoreEvents.finalize(SIGNER, Nip1.createAddressableEvent(SIGNER.getPublicKey(), "addressable", "test"));

        assertThat(validate(MoreEvents.finalize(SIGNER, Nip9.createDeletionEventForEvent(replaceable))).hasErrors(), is(false));
        assertThat(validate(MoreEvents.finalize(SIGNER, Nip9.createDeletionEventForEvent(addressable))).hasErrors(), is(false));
    }

    @Test
    void itShouldRejectDeletionEventWithForeignATag() {
        Event event = MoreEvents.finalize(SIGNER, emptyDeletionEvent()
                .addTags(MoreTags.a(30_000, OTHER_SIGNER.getPublicKey(), "foreign")));

        Errors errors = validate(event);
        assertThat(errorCodes(errors), is(List.of("nip9.refs.invalid")));
        assertThat(errors.getFieldError().getDefaultMessage(), is("Referencing events not signed by author is not permitted."));
    }

    @Test
    void itShouldRejectOnceIfAnyOfMultipleATagsIsForeign() {
        Event event = MoreEvents.finalize(SIGNER, emptyDeletionEvent()
                .addTags(MoreTags.a(30_000, SIGNER.getPublicKey(), "own"))
                .addTags(MoreTags.a(30_000, OTHER_SIGNER.getPublicKey(), "foreign0"))
                .addTags(MoreTags.a(30_000, OTHER_SIGNER.getPublicKey(), "foreign1")));

        assertThat(errorCodes(validate(event)), is(List.of("nip9.refs.invalid")));
    }

    @Test
    void itShouldRejectForeignATagEvenIfETagIsPresent() {
        Event event = MoreEvents.finalize(SIGNER, emptyDeletionEvent()
                .addTags(MoreTags.e(EventId.random()))
                .addTags(MoreTags.a(30_000, OTHER_SIGNER.getPublicKey(), "foreign")));

        assertThat(errorCodes(validate(event)), is(List.of("nip9.refs.invalid")));
    }
}
