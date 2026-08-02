package org.tbk.nostr.autoconfigure.template;

import org.junit.jupiter.api.Test;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.Errors;

import java.util.Arrays;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

class NostrTemplatePropertiesTest {

    private static Errors validate(String relayUri) {
        NostrTemplateProperties properties = new NostrTemplateProperties(relayUri);
        Errors errors = new BeanPropertyBindingResult(properties, "template");
        properties.validate(properties, errors);
        return errors;
    }

    @Test
    void itShouldSupportOnlyItself() {
        NostrTemplateProperties properties = new NostrTemplateProperties("wss://relay.example.org");
        assertThat(properties.supports(NostrTemplateProperties.class), is(true));
        assertThat(properties.supports(Object.class), is(false));
    }

    @Test
    void itShouldAcceptWebsocketUris() {
        for (String valid : List.of("wss://relay.example.org", "ws://localhost:7000", "wss://relay.example.org/path",
                "WSS://relay.example.org", "ws://127.0.0.1:7000/", " wss://relay.example.org ")) {
            assertThat("'%s' must be accepted".formatted(valid), validate(valid).hasErrors(), is(false));
        }
    }

    @Test
    void itShouldRejectEmptyValues() {
        for (String empty : Arrays.asList(null, "", " ")) {
            assertThat("'%s' must be rejected".formatted(empty), validate(empty).hasFieldErrors("relayUri"), is(true));
        }
    }

    @Test
    void itShouldRejectValuesThatAreNotWebsocketUris() {
        for (String invalid : List.of("https://relay.example.org", "http://relay.example.org", "relay.example.org",
                "wss//relay.example.org", "wss://relay example.org", "ftp://relay.example.org")) {
            assertThat("'%s' must be rejected".formatted(invalid), validate(invalid).hasFieldErrors("relayUri"), is(true));
        }
    }
}
