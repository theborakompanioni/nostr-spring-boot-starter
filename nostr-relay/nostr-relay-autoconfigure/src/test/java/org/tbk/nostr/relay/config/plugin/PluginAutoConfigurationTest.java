package org.tbk.nostr.relay.config.plugin;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.proto.EventRequest;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.plugin.Decision;
import org.tbk.nostr.relay.plugin.PublishPolicy;
import org.tbk.nostr.relay.support.plugin.PublishPolicyInterceptor;
import org.tbk.nostr.util.MoreEvents;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

class PluginAutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PluginAutoConfiguration.class));

    @Configuration(proxyBeanMethods = false)
    static class PoliciesConfig {
        @Bean
        @Order(200)
        PublishPolicy second() {
            return request -> Decision.blocked("second.");
        }

        @Bean
        @Order(100)
        PublishPolicy first() {
            return request -> Decision.blocked("first.");
        }
    }

    private static Request event() {
        Signer signer = SimpleSigner.random();
        return Request.newBuilder()
                .setEvent(EventRequest.newBuilder()
                        .setEvent(MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM"))))
                .build();
    }

    @Test
    void itShouldOrderPolicies() {
        NostrRequestContext requestContext = mock(NostrRequestContext.class);

        runner.withUserConfiguration(PoliciesConfig.class).run(context -> {
            assertThat(context.getBean(PublishPolicyInterceptor.class).preHandle(requestContext, event()), is(false));
            verify(requestContext).add(argThat((Response it) -> it.getOk().getMessage().equals("blocked: first.")));
        });
    }

    @Test
    void itShouldRunWithoutPlugins() {
        NostrRequestContext requestContext = mock(NostrRequestContext.class);

        runner.run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(context.getBean(PublishPolicyInterceptor.class).preHandle(requestContext, event()), is(true));
            verify(requestContext, never()).add(any());
        });
    }
}
