package org.tbk.nostr.relay.config;

import org.junit.jupiter.api.Test;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.Errors;

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

class NostrRelayPropertiesTest {

    private static Errors validate(List<String> hosts) {
        NostrRelayProperties properties = new NostrRelayProperties(null, null, null, null, null, null, null, null, null, hosts);
        Errors errors = new BeanPropertyBindingResult(properties, "relay");
        properties.validate(properties, errors);
        return errors;
    }

    @Test
    void itShouldNotRequireHosts() {
        assertThat(validate(null).hasErrors(), is(false));
        assertThat(validate(List.of()).hasErrors(), is(false));
        assertThat(new NostrRelayProperties(null, null, null, null, null, null, null, null, null, null).getHosts(), is(List.of()));
    }

    @Test
    void itShouldAcceptHostNames() {
        assertThat(validate(List.of("relay.example.org", "localhost", "Relay.Example.org")).hasErrors(), is(false));
    }

    @Test
    void itShouldRejectValuesThatAreNotHostNames() {
        for (String invalid : List.of("", " ", "wss://relay.example.org", "relay.example.org:443", "relay.example.org/",
                "relay.example.org/path", "user@relay.example.org", "relay example.org")) {
            assertThat("'%s' must be rejected".formatted(invalid), validate(List.of(invalid)).hasFieldErrors("hosts"), is(true));
        }
    }
}
