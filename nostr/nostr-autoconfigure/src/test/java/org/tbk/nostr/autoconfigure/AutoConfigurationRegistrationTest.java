package org.tbk.nostr.autoconfigure;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.core.io.ClassPathResource;
import org.tbk.nostr.autoconfigure.template.NostrTemplateAutoConfiguration;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

// ApplicationContextRunner tests register auto-configurations directly: verify how applications pick them up
class AutoConfigurationRegistrationTest {

    @Test
    void itShouldRegisterAutoConfigurations() {
        List<String> candidates = ImportCandidates.load(AutoConfiguration.class, getClass().getClassLoader())
                .getCandidates();

        assertThat(candidates, hasItem(NostrTemplateAutoConfiguration.class.getName()));
    }

    @Test
    void itShouldProvideConfigurationMetadata() throws Exception {
        String metadata = new ClassPathResource("META-INF/spring-configuration-metadata.json")
                .getContentAsString(StandardCharsets.UTF_8);

        assertThat(metadata, containsString("\"name\": \"org.tbk.nostr.template.relay-uri\""));
        assertThat(metadata, containsString("The websocket uri of the relay the template connects to"));
    }
}
