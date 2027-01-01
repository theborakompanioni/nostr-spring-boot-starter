package org.tbk.nostr.relay.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.ConfigurationPropertiesBindException;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.validation.BeanPropertyBindingResult;
import org.springframework.validation.Errors;

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

class NostrRelayPropertiesTest {

    private static Errors validate(List<String> hosts) {
        NostrRelayProperties properties = new NostrRelayProperties(null, null, null, null, null, null, null, null, null, hosts, null, null, null, null);
        Errors errors = new BeanPropertyBindingResult(properties, "relay");
        properties.validate(properties, errors);
        return errors;
    }

    @Test
    void itShouldNotRequireHosts() {
        assertThat(validate(null).hasErrors(), is(false));
        assertThat(validate(List.of()).hasErrors(), is(false));
        assertThat(new NostrRelayProperties(null, null, null, null, null, null, null, null, null, null, null, null, null, null).getHosts(), is(List.of()));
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

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(NostrRelayProperties.class)
    static class PropertiesConfig {
    }

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(PropertiesConfig.class);

    @Test
    void itShouldLeavePluginPropertiesToThePlugins() {
        runner.withPropertyValues(
                        "org.tbk.nostr.relay.plugin.pubkey-access.enabled=true",
                        "org.tbk.nostr.relay.plugin.pubkey-access.allowed[0]=npub1",
                        "org.tbk.nostr.relay.plugin.pubkey-access.database.refresh-interval=1m")
                .run(context -> assertThat(context.getStartupFailure(), is(nullValue())));
    }

    @Test
    void itShouldAcceptTrustedPorts() {
        for (int port : List.of(1, 8081, 65535)) {
            runner.withPropertyValues("org.tbk.nostr.relay.trusted-port=" + port)
                    .run(context -> assertThat(context.getStartupFailure(), is(nullValue())));
        }
    }

    @Test
    void itShouldAcceptAnEmptyTrustedPort() {
        runner.withPropertyValues("org.tbk.nostr.relay.trusted-port=").run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(context.getBean(NostrRelayProperties.class).getTrustedPort(), is(nullValue()));
        });
    }

    @Test
    void itShouldRefuseInvalidTrustedPorts() {
        for (int port : List.of(0, -1, 65536)) {
            runner.withPropertyValues("org.tbk.nostr.relay.trusted-port=" + port).run(context -> {
                assertThat(context.getStartupFailure(), is(instanceOf(ConfigurationPropertiesBindException.class)));
                Throwable cause = NestedExceptionUtils.getMostSpecificCause(context.getStartupFailure());
                assertThat(cause, is(instanceOf(BindValidationException.class)));
                assertThat(cause.getMessage(), containsString("trustedPort"));
            });
        }
    }

    @Test
    void itShouldRefuseUnknownProperties() {
        runner.withPropertyValues("org.tbk.nostr.relay.max-limt=1")
                .run(context -> assertThat(context.getStartupFailure(), is(notNullValue())));
    }
}
