package org.tbk.nostr.relay.config.plugin;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.web.socket.TextMessage;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.EventRequest;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.Request;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.NostrSupport;
import org.tbk.nostr.relay.NostrWebSocketHandler;
import org.tbk.nostr.relay.config.NostrRelayAutoConfiguration;
import org.tbk.nostr.relay.handler.ParseErrorHandler;
import org.tbk.nostr.relay.plugin.CommandHandler;
import org.tbk.nostr.relay.plugin.Decision;
import org.tbk.nostr.relay.plugin.EventReader;
import org.tbk.nostr.relay.plugin.MessagePolicy;
import org.tbk.nostr.relay.plugin.PublishPolicy;
import org.tbk.nostr.relay.support.plugin.PublishPolicyInterceptor;
import org.tbk.nostr.util.MoreEvents;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Set;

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

    // e.g. to join: the author cannot be on the list yet
    @Test
    void itShouldPassCommandsOfAuthorsNotAllowed() {
        NostrRequestContext requestContext = mock(NostrRequestContext.class);
        CommandHandler handler = mock(CommandHandler.class);
        when(handler.kinds()).thenReturn(Set.of(1));

        runner.withBean(PublishPolicy.class, () -> request -> Decision.notAllowed("not on the list."))
                .withBean(CommandHandler.class, () -> handler)
                .run(context -> assertThat(context.getBean(PublishPolicyInterceptor.class).preHandle(requestContext, event()), is(true)));
    }

    @Test
    void itShouldKeepACustomParseErrorHandler() {
        ParseErrorHandler custom = mock(ParseErrorHandler.class);
        NostrRequestContext requestContext = mock(NostrRequestContext.class);
        TextMessage message = new TextMessage("not json");
        Exception error = new IllegalArgumentException("not json");

        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(PluginAutoConfiguration.class, NostrRelayAutoConfiguration.class))
                .withBean(NostrSupport.class, () -> mock(NostrSupport.class))
                .withBean(ParseErrorHandler.class, () -> custom)
                .run(context -> {
                    context.getBean(NostrWebSocketHandler.class).handleParseError(requestContext, message, error);
                    verify(custom).handleParseError(requestContext, message, error);
                });
    }

    @Test
    void itShouldAskMessagePoliciesForUnreadableMessages() {
        NostrRequestContext requestContext = mock(NostrRequestContext.class);

        new WebApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(PluginAutoConfiguration.class, NostrRelayAutoConfiguration.class))
                .withBean(NostrSupport.class, () -> mock(NostrSupport.class))
                .withBean(MessagePolicy.class, () -> request -> Decision.rateLimited("slow down."))
                .run(context -> {
                    context.getBean(NostrWebSocketHandler.class).handleParseError(requestContext,
                            new TextMessage("not json"), new IllegalArgumentException("not json"));
                    verify(requestContext).add(argThat((Response it) -> it.getNotice().getMessage().equals("rate-limited: slow down.")));
                });
    }

    @Test
    void itShouldReadStoredEvents() {
        NostrSupport support = mock(NostrSupport.class);
        Filter filter = Filter.newBuilder().setLimit(2).build();
        Event newest = event().getEvent().getEvent();
        Event oldest = event().getEvent().getEvent();
        when(support.findAll(List.of(filter))).thenReturn(Flux.just(newest, oldest));

        runner.withBean(NostrSupport.class, () -> support).run(context ->
                assertThat(context.getBean(EventReader.class).find(filter), contains(newest, oldest)));
    }

    @Test
    void itShouldNotNeedAStore() {
        runner.run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(context.getBeansOfType(EventReader.class).values(), is(empty()));
        });
    }
}
