package org.tbk.nostr.relay.config;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;

// the configuration processor only sees lombok-generated @ConstructorBinding constructors if lombok runs first
class ConfigurationMetadataTest {

    @Test
    void itShouldContainPropertiesBoundViaLombokConstructors() throws Exception {
        String metadata = new ClassPathResource("META-INF/spring-configuration-metadata.json")
                .getContentAsString(StandardCharsets.UTF_8);

        for (String property : List.of(
                "org.tbk.nostr.relay.enabled",
                "org.tbk.nostr.relay.public-access",
                "org.tbk.nostr.relay.websocket-path",
                "org.tbk.nostr.relay.max-filter-count",
                "org.tbk.nostr.relay.ping-interval",
                "org.tbk.nostr.relay.hosts",
                "org.tbk.nostr.relay.trusted-port",
                "org.tbk.nostr.nip11.enabled",
                "org.tbk.nostr.nip11.relay-info.name",
                "org.tbk.nostr.nip13.min-pow-difficulty",
                "org.tbk.nostr.nip42.enabled",
                "org.tbk.nostr.nip62.enabled",
                "org.tbk.nostr.nip42.max-challenge-timestamp-offset-interval"
        )) {
            assertThat(metadata, containsString("\"name\": \"%s\"".formatted(property)));
        }
    }
}
