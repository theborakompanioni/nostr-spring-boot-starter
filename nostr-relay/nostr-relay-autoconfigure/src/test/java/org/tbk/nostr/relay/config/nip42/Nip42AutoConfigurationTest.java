package org.tbk.nostr.relay.config.nip42;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.NestedExceptionUtils;
import org.tbk.nostr.relay.nip42.handler.SimpleAuthRequestHandler;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

class Nip42AutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(Nip42AutoConfiguration.class));

    @Test
    void itShouldNotBeActiveByDefault() {
        runner.run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(context.getBeansOfType(SimpleAuthRequestHandler.class).values(), is(empty()));
        });
    }

    // the host the client connected to (Host header) is controlled by the client: relay hosts must be configured.
    // Starting with hosts is covered by the relay example's NIP-42 tests.
    @Test
    void itShouldRequireRelayHostsIfEnabled() {
        runner.withPropertyValues("org.tbk.nostr.nip42.enabled=true").run(context -> {
            assertThat(context.getStartupFailure(), is(notNullValue()));
            assertThat(NestedExceptionUtils.getMostSpecificCause(context.getStartupFailure()).getMessage(),
                    containsString("'org.tbk.nostr.relay.hosts' must not be empty"));
        });
    }
}
