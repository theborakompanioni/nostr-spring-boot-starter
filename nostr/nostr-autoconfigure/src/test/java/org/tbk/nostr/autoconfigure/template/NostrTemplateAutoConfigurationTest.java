package org.tbk.nostr.autoconfigure.template;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.NestedExceptionUtils;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.template.NostrTemplate;
import org.tbk.nostr.template.SimpleNostrTemplate;

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

class NostrTemplateAutoConfigurationTest {

    private final ApplicationContextRunner contextRunner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(NostrTemplateAutoConfiguration.class));

    @Test
    void itShouldCreateTemplateIfRelayUriIsConfigured() {
        contextRunner.withPropertyValues("org.tbk.nostr.template.relay-uri=wss://relay.example.org")
                .run(context -> {
                    assertThat(context.getStartupFailure(), is(nullValue()));
                    assertThat(context.getBean(NostrTemplate.class).getRelayUri(),
                            is(RelayUri.parse("wss://relay.example.org")));
                });
    }

    @Test
    void itShouldNotCreateTemplateIfRelayUriIsMissing() {
        contextRunner.run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(context.getBeansOfType(NostrTemplate.class).isEmpty(), is(true));
            assertThat(context.getBeansOfType(NostrTemplateProperties.class).isEmpty(), is(true));
        });
    }

    @Test
    void itShouldNotCreateTemplateIfTemplateModuleIsMissing() {
        contextRunner.withClassLoader(new FilteredClassLoader(NostrTemplate.class))
                .withPropertyValues("org.tbk.nostr.template.relay-uri=wss://relay.example.org")
                .run(context -> {
                    assertThat(context.getStartupFailure(), is(nullValue()));
                    assertThat(context.getBeansOfType(NostrTemplateProperties.class).isEmpty(), is(true));
                });
    }

    @Test
    void itShouldBackOffIfTemplateIsProvided() {
        NostrTemplate custom = new SimpleNostrTemplate(RelayUri.parse("ws://localhost:1234"));

        contextRunner.withPropertyValues("org.tbk.nostr.template.relay-uri=wss://relay.example.org")
                .withBean(NostrTemplate.class, () -> custom)
                .run(context -> {
                    assertThat(context.getStartupFailure(), is(nullValue()));
                    assertThat(context.getBean(NostrTemplate.class), is(sameInstance(custom)));
                });
    }

    // properties of other modules (e.g. the relay) share the "org.tbk.nostr" prefix
    @Test
    void itShouldIgnorePropertiesOfOtherModules() {
        contextRunner.withPropertyValues(
                        "org.tbk.nostr.template.relay-uri=wss://relay.example.org",
                        "org.tbk.nostr.relay.max-filter-count=5"
                )
                .run(context -> {
                    assertThat(context.getStartupFailure(), is(nullValue()));
                    assertThat(context.getBeansOfType(NostrTemplate.class).size(), is(1));
                });
    }

    @Test
    void itShouldFailOnInvalidRelayUri() {
        for (String invalid : List.of("", " ", "https://relay.example.org", "relay.example.org", "wss://relay example.org")) {
            contextRunner.withPropertyValues("org.tbk.nostr.template.relay-uri=" + invalid)
                    .run(context -> {
                        assertThat("'%s' must be rejected".formatted(invalid), context.getStartupFailure(), is(notNullValue()));
                        assertThat(NestedExceptionUtils.getMostSpecificCause(context.getStartupFailure()),
                                is(instanceOf(BindValidationException.class)));
                    });
        }
    }

    @Test
    void itShouldFailOnUnknownTemplateProperties() {
        contextRunner.withPropertyValues(
                        "org.tbk.nostr.template.relay-uri=wss://relay.example.org",
                        "org.tbk.nostr.template.relay-url=wss://relay.example.org"
                )
                .run(context -> assertThat(context.getStartupFailure(), is(notNullValue())));
    }
}
