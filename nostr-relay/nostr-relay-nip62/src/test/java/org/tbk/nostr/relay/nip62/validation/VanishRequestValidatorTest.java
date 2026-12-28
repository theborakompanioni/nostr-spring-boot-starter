package org.tbk.nostr.relay.nip62.validation;

import org.junit.jupiter.api.Test;
import org.springframework.validation.BindException;
import org.springframework.validation.ValidationUtils;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.TagValue;

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.empty;

class VanishRequestValidatorTest {
    private static final String MISSING = "invalid: Missing relay tag.";
    private static final String MISMATCH = "blocked: Request to vanish is not addressed to this relay.";

    private final VanishRequestValidator sut = new VanishRequestValidator(List.of("relay.example.org", "Other.Example.org"));

    private final VanishRequestValidator withoutHosts = new VanishRequestValidator(List.of());

    private static Event event(int kind, String... relays) {
        Event.Builder event = Event.newBuilder().setKind(kind);
        for (String relay : relays) {
            event.addTags(TagValue.newBuilder().setName("relay").addValues(relay));
        }
        return event.build();
    }

    private static List<String> validate(VanishRequestValidator validator, Event event) {
        BindException errors = new BindException(event, "event");
        ValidationUtils.invokeValidator(validator, event, errors);
        return errors.getAllErrors().stream().map(it -> it.getDefaultMessage()).toList();
    }

    @Test
    void itShouldAcceptRequestsNamingThisRelay() {
        for (String relay : List.of("wss://relay.example.org", "wss://relay.example.org/", "ws://relay.example.org",
                "wss://RELAY.example.org", "wss://relay.example.org:8443/path", "wss://other.example.org",
                "wss://relay.example.org.", "wss://relay.example.org.:8443", "wss://user@relay.example.org")) {
            assertThat(relay, validate(sut, event(62, relay)), is(empty()));
        }
    }

    @Test
    void itShouldAcceptHostsWithATrailingDot() {
        VanishRequestValidator validator = new VanishRequestValidator(List.of("relay.example.org."));

        assertThat(validate(validator, event(62, "wss://relay.example.org")), is(empty()));
        assertThat(validate(validator, event(62, "wss://relay.example.org.")), is(empty()));
    }

    @Test
    void itShouldCompareIpAddressesAsWritten() {
        VanishRequestValidator validator = new VanishRequestValidator(List.of("127.0.0.1", "[::1]"));

        assertThat(validate(validator, event(62, "ws://127.0.0.1:7000")), is(empty()));
        assertThat(validate(validator, event(62, "ws://[::1]:7000")), is(empty()));
        assertThat(validate(validator, event(62, "ws://[0:0:0:0:0:0:0:1]:7000")), contains(MISMATCH));
    }

    // only the first value of a tag counts
    @Test
    void itShouldIgnoreFurtherValuesOfATag() {
        Event event = Event.newBuilder().setKind(62)
                .addTags(TagValue.newBuilder().setName("relay").addValues("wss://elsewhere.example.com").addValues("wss://relay.example.org"))
                .build();

        assertThat(validate(sut, event), contains(MISMATCH));
    }

    @Test
    void itShouldAcceptRequestsToAllRelays() {
        assertThat(validate(sut, event(62, "ALL_RELAYS")), is(empty()));
        assertThat(validate(withoutHosts, event(62, "ALL_RELAYS")), is(empty()));
    }

    @Test
    void itShouldAcceptRequestsIfAnyTagMatches() {
        assertThat(validate(sut, event(62, "wss://elsewhere.example.com", "wss://relay.example.org")), is(empty()));
        assertThat(validate(sut, event(62, "wss://elsewhere.example.com", "ALL_RELAYS")), is(empty()));
        assertThat(validate(sut, event(62, "not a relay", "wss://relay.example.org")), is(empty()));
    }

    @Test
    void itShouldRefuseRequestsToOtherRelays() {
        assertThat(validate(sut, event(62, "wss://elsewhere.example.com")), contains(MISMATCH));
        assertThat(validate(sut, event(62, "wss://relay.example.org.evil.example.com")), contains(MISMATCH));
        assertThat(validate(sut, event(62, "wss://elsewhere.example.com", "wss://another.example.com")), contains(MISMATCH));
    }

    @Test
    void itShouldRefuseRequestsWithoutRelay() {
        assertThat(validate(sut, event(62)), contains(MISSING));
        assertThat(validate(withoutHosts, event(62)), contains(MISSING));
        assertThat(validate(sut, Event.newBuilder().setKind(62).addTags(TagValue.newBuilder().setName("relay")).build()), contains(MISSING));
    }

    // neither a relay nor ALL_RELAYS: such tags do not count
    @Test
    void itShouldIgnoreRelayTagsThatAreNoRelays() {
        for (String relay : List.of("", "all_relays", "relay.example.org", "https://relay.example.org", "not a relay")) {
            assertThat(relay, validate(sut, event(62, relay)), contains(MISSING));
            assertThat(relay, validate(withoutHosts, event(62, relay)), contains(MISSING));
            assertThat(relay, validate(sut, event(62, relay, "wss://elsewhere.example.com")), contains(MISMATCH));
        }
    }

    // without hosts, the relay cannot tell whether it is named
    @Test
    void itShouldAcceptRequestsToAllRelaysOnlyWithoutHosts() {
        assertThat(validate(withoutHosts, event(62, "wss://elsewhere.example.com")), contains(MISMATCH));
        assertThat(validate(withoutHosts, event(62, "wss://relay.example.org", "wss://localhost")), contains(MISMATCH));
        assertThat(validate(withoutHosts, event(62, "wss://elsewhere.example.com", "ALL_RELAYS")), is(empty()));
    }

    @Test
    void itShouldNotCareAboutOtherKinds() {
        assertThat(validate(sut, event(1)), is(empty()));
        assertThat(validate(sut, event(1, "wss://elsewhere.example.com")), is(empty()));
        assertThat(validate(sut, event(5)), is(empty()));
    }
}
