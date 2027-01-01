package org.tbk.nostr.relay.plugin.ratelimit.config;

import com.google.common.base.Throwables;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.tbk.nostr.relay.plugin.Client;
import org.tbk.nostr.relay.plugin.Decision;
import org.tbk.nostr.relay.plugin.MessagePolicy;
import org.tbk.nostr.relay.plugin.MessageRequest;
import org.tbk.nostr.relay.plugin.MessageType;
import org.tbk.nostr.relay.plugin.ratelimit.RateLimit;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Optional;
import java.util.Set;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RateLimitPluginAutoConfigurationTest {

    private static final String PREFIX = "org.tbk.nostr.relay.plugin.rate-limit.";

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(RateLimitPluginAutoConfiguration.class));

    private final ApplicationContextRunner enabled = runner.withPropertyValues(PREFIX + "enabled=true");

    private static String validationErrors(Throwable failure) {
        Throwable rootCause = Throwables.getRootCause(failure);
        if (rootCause instanceof BindValidationException e) {
            return e.getValidationErrors().getAllErrors().toString();
        }
        throw new AssertionError("not a BindValidationException: " + rootCause, rootCause);
    }

    @Test
    void itShouldBeOffByDefault() {
        runner.run(context -> assertThat(context.getBeansOfType(MessagePolicy.class).values(), is(empty())));
        runner.withPropertyValues(PREFIX + "events-per-ip.burst=1")
                .run(context -> assertThat(context.getBeansOfType(MessagePolicy.class).values(), is(empty())));
        runner.withPropertyValues(PREFIX + "enabled=false")
                .run(context -> assertThat(context.getBeansOfType(MessagePolicy.class).values(), is(empty())));
    }

    @Test
    void itShouldUseTheDefaults() {
        enabled.run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            RateLimitPluginProperties properties = context.getBean(RateLimitPluginProperties.class);
            assertThat(properties.eventsPerIp(), is(new RateLimit("events-per-ip", 30, 60)));
            assertThat(properties.requestsPerIp(), is(new RateLimit("requests-per-ip", 60, 200)));
            assertThat(properties.eventsPerPubkey(), is(Optional.empty()));
        });
    }

    @Test
    void itShouldKeepTheDefaultOfTheOtherValue() {
        enabled.withPropertyValues(PREFIX + "events-per-ip.burst=100", PREFIX + "requests-per-ip.per-minute=5").run(context -> {
            RateLimitPluginProperties properties = context.getBean(RateLimitPluginProperties.class);
            assertThat(properties.eventsPerIp(), is(new RateLimit("events-per-ip", 30, 100)));
            assertThat(properties.requestsPerIp(), is(new RateLimit("requests-per-ip", 5, 200)));
        });
    }

    @Test
    void itShouldLimitEventsPerPubkeyIfSet() {
        enabled.withPropertyValues(PREFIX + "events-per-pubkey.per-minute=60", PREFIX + "events-per-pubkey.burst=120").run(context -> {
            assertThat(context.getBean(RateLimitPluginProperties.class).eventsPerPubkey(),
                    is(Optional.of(new RateLimit("events-per-pubkey", 60, 120))));
        });
    }

    @Test
    void itShouldApplyTheSettings() throws UnknownHostException {
        MessageRequest request = mock(MessageRequest.class);
        Client client = mock(Client.class);
        when(request.type()).thenReturn(MessageType.EVENT);
        when(request.client()).thenReturn(client);
        when(client.address()).thenReturn(Optional.of(InetAddress.getByName("192.0.2.1")));
        when(client.authenticatedKeys()).thenReturn(Set.of());

        enabled.withPropertyValues(PREFIX + "events-per-ip.burst=1").run(context -> {
            MessagePolicy policy = context.getBean(MessagePolicy.class);
            assertThat(policy.check(request), is(Decision.accept()));
            assertThat(policy.check(request), is(Decision.rateLimited("too many events, slow down.")));
        });
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "events-per-ip.burst=0|eventsPerIp.burst",
            "requests-per-ip.burst=-1|requestsPerIp.burst",
            "events-per-ip.per-minute=0|eventsPerIp.perMinute",
            "events-per-pubkey.burst=5|eventsPerPubkey.perMinute",
            "events-per-pubkey.per-minute=2|eventsPerPubkey.burst",
    })
    void itShouldRefuseInvalidSettings(String property, String field) {
        enabled.withPropertyValues(PREFIX + property).run(context -> {
            assertThat(context.getStartupFailure() == null, is(false));
            assertThat(validationErrors(context.getStartupFailure()), containsString(field));
        });
    }

    @Test
    void itShouldBeOffWithTheRelay() {
        enabled.withPropertyValues("org.tbk.nostr.relay.enabled=false")
                .run(context -> assertThat(context.getBeansOfType(RateLimitPluginAutoConfiguration.class).isEmpty(), is(true)));
    }
}
