package org.tbk.nostr.relay.validation;

import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.validation.BindException;
import org.springframework.validation.Errors;
import org.springframework.validation.ValidationUtils;
import org.tbk.nostr.proto.Event;

import java.util.Locale;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

class CreatedAtLimitEventValidatorTest {

    private static Event event(long createdAt) {
        return Event.newBuilder().setKind(1).setCreatedAt(createdAt).build();
    }

    private static Errors validate(CreatedAtLimitEventValidator sut, Event event) {
        BindException errors = new BindException(event, "event");
        ValidationUtils.invokeValidator(sut, event, errors);
        return errors;
    }

    @Test
    void itShouldAcceptEverythingWithoutLimits() {
        CreatedAtLimitEventValidator sut = new CreatedAtLimitEventValidator(null, null);

        assertThat(validate(sut, event(Long.MIN_VALUE)).hasErrors(), is(false));
        assertThat(validate(sut, event(0L)).hasErrors(), is(false));
        assertThat(validate(sut, event(Long.MAX_VALUE)).hasErrors(), is(false));
    }

    @Test
    void itShouldTreatLowerLimitAsInclusive() {
        CreatedAtLimitEventValidator sut = new CreatedAtLimitEventValidator(100L, null);

        assertThat(validate(sut, event(99L)).hasErrors(), is(true));
        assertThat(validate(sut, event(100L)).hasErrors(), is(false));
        assertThat(validate(sut, event(101L)).hasErrors(), is(false));
        assertThat(validate(sut, event(Long.MAX_VALUE)).hasErrors(), is(false));
    }

    @Test
    void itShouldTreatUpperLimitAsInclusive() {
        CreatedAtLimitEventValidator sut = new CreatedAtLimitEventValidator(null, 200L);

        assertThat(validate(sut, event(Long.MIN_VALUE)).hasErrors(), is(false));
        assertThat(validate(sut, event(199L)).hasErrors(), is(false));
        assertThat(validate(sut, event(200L)).hasErrors(), is(false));
        assertThat(validate(sut, event(201L)).hasErrors(), is(true));
    }

    @Test
    void itShouldApplyBothLimits() {
        CreatedAtLimitEventValidator sut = new CreatedAtLimitEventValidator(100L, 200L);

        assertThat(validate(sut, event(99L)).hasErrors(), is(true));
        assertThat(validate(sut, event(100L)).hasErrors(), is(false));
        assertThat(validate(sut, event(150L)).hasErrors(), is(false));
        assertThat(validate(sut, event(200L)).hasErrors(), is(false));
        assertThat(validate(sut, event(201L)).hasErrors(), is(true));
    }

    @Test
    void itShouldAcceptOnlyExactValueIfLimitsAreEqual() {
        CreatedAtLimitEventValidator sut = new CreatedAtLimitEventValidator(100L, 100L);

        assertThat(validate(sut, event(99L)).hasErrors(), is(true));
        assertThat(validate(sut, event(100L)).hasErrors(), is(false));
        assertThat(validate(sut, event(101L)).hasErrors(), is(true));
    }

    @Test
    void itShouldRenderLowerLimitErrorMessage() {
        CreatedAtLimitEventValidator sut = new CreatedAtLimitEventValidator(100L, 200L);

        Errors errors = validate(sut, event(99L));
        assertThat(errors.getErrorCount(), is(1));
        assertThat(errors.getFieldError("createdAt").getCode(), is("event.created_at.invalid"));
        assertThat(new StaticMessageSource().getMessage(errors.getFieldError("createdAt"), Locale.ROOT),
                is("'created_at' timestamp 99 is less than lower limit 100."));
    }

    @Test
    void itShouldRenderUpperLimitErrorMessage() {
        CreatedAtLimitEventValidator sut = new CreatedAtLimitEventValidator(100L, 200L);

        Errors errors = validate(sut, event(201L));
        assertThat(errors.getErrorCount(), is(1));
        assertThat(new StaticMessageSource().getMessage(errors.getFieldError("createdAt"), Locale.ROOT),
                is("'created_at' timestamp 201 is greater than upper limit 200."));
    }
}
