package org.tbk.nostr.starter;

import org.junit.jupiter.api.Test;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.template.NostrTemplate;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

// the starter must provide everything an application needs at runtime (e.g. a websocket client implementation)
class NostrStarterTest {

    @SpringBootConfiguration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class TestApplication {
    }

    private static ConfigurableApplicationContext run(String... args) {
        return new SpringApplicationBuilder(TestApplication.class).run(args);
    }

    @Test
    void itShouldCreateTemplateIfRelayUriIsConfigured() {
        try (ConfigurableApplicationContext context = run(
                "--server.port=0",
                "--org.tbk.nostr.template.relay-uri=wss://relay.example.org"
        )) {
            assertThat(context.getBean(NostrTemplate.class).getRelayUri(), is(RelayUri.parse("wss://relay.example.org")));
        }
    }

    @Test
    void itShouldStartWithoutTemplateIfRelayUriIsMissing() {
        try (ConfigurableApplicationContext context = run("--server.port=0")) {
            assertThat(context.getBeansOfType(NostrTemplate.class).isEmpty(), is(true));
        }
    }

    @Test
    void itShouldStartAsNonWebApplication() {
        try (ConfigurableApplicationContext context = run(
                "--spring.main.web-application-type=none",
                "--org.tbk.nostr.template.relay-uri=wss://relay.example.org"
        )) {
            assertThat(context.getBeansOfType(NostrTemplate.class).size(), is(1));
        }
    }
}
