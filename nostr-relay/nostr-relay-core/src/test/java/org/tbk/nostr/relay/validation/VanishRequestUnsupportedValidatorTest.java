package org.tbk.nostr.relay.validation;

import org.junit.jupiter.api.Test;
import org.springframework.validation.BindException;
import org.springframework.validation.ValidationUtils;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.TagValue;

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;

class VanishRequestUnsupportedValidatorTest {

    private final VanishRequestUnsupportedValidator sut = new VanishRequestUnsupportedValidator();

    private List<String> validate(Event event) {
        BindException errors = new BindException(event, "event");
        ValidationUtils.invokeValidator(sut, event, errors);
        return errors.getAllErrors().stream().map(it -> it.getDefaultMessage()).toList();
    }

    @Test
    void itShouldRefuseRequestsToVanish() {
        Event toAllRelays = Event.newBuilder().setKind(62)
                .addTags(TagValue.newBuilder().setName("relay").addValues("ALL_RELAYS"))
                .build();

        assertThat(validate(toAllRelays), contains("blocked: Requests to vanish (NIP-62) are not supported."));
        assertThat(validate(Event.newBuilder().setKind(62).build()), contains("blocked: Requests to vanish (NIP-62) are not supported."));
    }

    @Test
    void itShouldNotCareAboutOtherKinds() {
        assertThat(validate(Event.newBuilder().setKind(1).build()), is(empty()));
        assertThat(validate(Event.newBuilder().setKind(5).build()), is(empty()));
    }
}
