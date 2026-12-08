package org.tbk.nostr.relay.config.nip42;

import org.junit.jupiter.api.Test;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.Errors;

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

class Nip42PropertiesTest {

    private static Errors validate(boolean enabled, List<String> relayHosts) {
        Nip42Properties properties = new Nip42Properties(enabled, null, relayHosts);
        Errors errors = new BeanPropertyBindingResult(properties, "nip42");
        properties.validate(properties, errors);
        return errors;
    }

    // the host the client connected to (Host header) is controlled by the client: relay hosts must be configured
    @Test
    void itShouldRequireRelayHostsIfEnabled() {
        assertThat(validate(true, null).hasFieldErrors("relayHosts"), is(true));
        assertThat(validate(true, List.of()).hasFieldErrors("relayHosts"), is(true));
        assertThat(validate(false, List.of()).hasErrors(), is(false));
    }

    @Test
    void itShouldAcceptHostNames() {
        assertThat(validate(true, List.of("relay.example.org", "localhost", "Relay.Example.org")).hasErrors(), is(false));
    }

    @Test
    void itShouldRejectValuesThatAreNotHostNames() {
        for (String invalid : List.of("", " ", "wss://relay.example.org", "relay.example.org:443", "relay.example.org/",
                "relay.example.org/path", "user@relay.example.org", "relay example.org")) {
            assertThat("'%s' must be rejected".formatted(invalid), validate(true, List.of(invalid)).hasFieldErrors("relayHosts"), is(true));
        }
    }
}
