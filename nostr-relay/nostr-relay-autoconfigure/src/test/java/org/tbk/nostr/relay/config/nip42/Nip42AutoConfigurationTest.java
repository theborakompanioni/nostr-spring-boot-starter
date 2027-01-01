package org.tbk.nostr.relay.config.nip42;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.core.NestedExceptionUtils;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.EventRequest;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.interceptor.AuthenticationChallenger;
import org.tbk.nostr.relay.nip42.handler.SimpleAuthRequestHandler;
import org.tbk.nostr.relay.nip42.interceptor.AuthenticationInterceptor;
import org.tbk.nostr.util.MoreTags;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class Nip42AutoConfigurationTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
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

    // also asked by plugins
    @Test
    void itShouldUseACustomChallenger() {
        AuthenticationChallenger custom = mock(AuthenticationChallenger.class);
        NostrRequestContext requestContext = mock(NostrRequestContext.class);
        // protected events (NIP-70) require authentication
        Request request = Request.newBuilder()
                .setEvent(EventRequest.newBuilder().setEvent(Event.newBuilder().addTags(MoreTags.named("-"))))
                .build();

        runner.withPropertyValues("org.tbk.nostr.nip42.enabled=true", "org.tbk.nostr.relay.hosts=localhost")
                .withBean(AuthenticationChallenger.class, () -> custom)
                .run(context -> {
                    assertThat(context.getStartupFailure(), is(nullValue()));
                    assertThat(context.getBean(AuthenticationChallenger.class), is(sameInstance(custom)));

                    context.getBean(AuthenticationInterceptor.class).preHandleUnauthenticated(requestContext, request);
                    verify(custom).challenge(requestContext);
                });
    }
}
