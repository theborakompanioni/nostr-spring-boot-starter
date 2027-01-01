package org.tbk.nostr.relay.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ReactiveWebApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletPath;

import static org.assertj.core.api.Assertions.assertThat;

@ExtendWith(OutputCaptureExtension.class)
class NostrRelayUnsupportedWebApplicationAutoConfigurationTest {
    private final ReactiveWebApplicationContextRunner runner = new ReactiveWebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(NostrRelayAutoConfiguration.class,
                    NostrRelayWebSocketAutoConfiguration.class, NostrRelayUnsupportedWebApplicationAutoConfiguration.class));

    @Test
    void itShouldSayWhyThereIsNoRelay(CapturedOutput output) {
        runner.run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(NostrRelayAutoConfiguration.class));
        assertThat(output).contains("There is no nostr relay: it needs a servlet web application");
    }

    @Test
    void itShouldSayThatItNeedsSpringMvc(CapturedOutput output) {
        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(NostrRelayAutoConfiguration.class, NostrRelayWebSocketAutoConfiguration.class,
                        NostrRelayUnsupportedWebApplicationAutoConfiguration.class))
                .withClassLoader(new FilteredClassLoader(DispatcherServletPath.class))
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(NostrRelayAutoConfiguration.class));
        assertThat(output).contains("There is no nostr relay: it needs").contains("Spring MVC");
    }

    @Test
    void itShouldSayNothingIfTheRelayIsOff(CapturedOutput output) {
        runner.withPropertyValues("org.tbk.nostr.relay.enabled=false").run(context -> assertThat(context).hasNotFailed());
        assertThat(output).doesNotContain("There is no nostr relay");
    }
}
