package org.tbk.nostr.relay.starter;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.tbk.nostr.base.EventId;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.relay.EventStreamSupport;
import org.tbk.nostr.relay.NostrRelayPublisher;
import org.tbk.nostr.relay.NostrSupport;
import org.tbk.nostr.relay.SubscriptionSupport;
import org.tbk.nostr.relay.nip1.Nip1Support;
import org.tbk.nostr.relay.nip9.Nip9Support;
import org.tbk.nostr.relay.support.SimpleEventStreamSupport;
import org.tbk.nostr.relay.validation.DefaultEventValidator;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.util.MoreEvents;
import org.tbk.nostr.util.MoreTags;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Parts of the relay are replaced by beans of the application.
 */
class CustomizedRelayTest {
    private final Event rolledBack = MoreEvents.createFinalizedTextNote(SimpleSigner.random(), "rolled back");
    private final Event committed = MoreEvents.createFinalizedTextNote(SimpleSigner.random(), "committed");

    @TempDir
    Path directory;

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withUserConfiguration(Application.class)
            .withPropertyValues("org.tbk.nostr.store.url=jdbc:sqlite::memory:");

    @EnableAutoConfiguration
    @Configuration(proxyBeanMethods = false)
    static class Application {
    }

    static class MemoryNostrSupport implements NostrSupport {
        @Override
        public Mono<OkResponse> createEvent(Event event) {
            return Mono.just(OkResponse.newBuilder().setEventId(event.getId()).setSuccess(true).build());
        }

        @Override
        public Flux<Event> findAll(Collection<Filter> filters) {
            return Flux.empty();
        }
    }

    record ChatHandler(WebSocketHandler handler) {
    }

    @Configuration(proxyBeanMethods = false)
    static class OwnWebSocketHandler {
        @Bean
        WebSocketHandler chat() {
            return new TextWebSocketHandler();
        }

        @Bean
        ChatHandler chatHandler(WebSocketHandler anyName) {
            return new ChatHandler(anyName);
        }
    }

    @Test
    void itShouldUseTheNostrSupportOfTheApplication() {
        runner.withBean(MemoryNostrSupport.class)
                .withPropertyValues("org.tbk.nostr.store.enabled=false")
                .run(context -> {
                    assertThat(context).hasNotFailed().doesNotHaveBean(EventStore.class)
                            .hasSingleBean(NostrSupport.class).hasSingleBean(NostrRelayPublisher.class);
                    Event event = MoreEvents.createFinalizedTextNote(SimpleSigner.random(), "GM");
                    assertThat(context.getBean(NostrRelayPublisher.class).publish(event).getSuccess()).isTrue();
                });
    }

    @Test
    void itShouldPreferTheNostrSupportOfTheApplicationToTheStore() {
        runner.withBean(MemoryNostrSupport.class).run(context -> assertThat(context).hasNotFailed()
                .hasSingleBean(NostrSupport.class).hasSingleBean(NostrRelayPublisher.class).hasSingleBean(EventStreamSupport.class));
    }

    @Test
    void itShouldUseOtherPartsOfTheApplication() {
        NostrRelayPublisher publisher = mock(NostrRelayPublisher.class);
        DefaultEventValidator validator = new DefaultEventValidator();
        FilterRegistrationBean<?> filter = new FilterRegistrationBean<>((request, response, chain) -> chain.doFilter(request, response));
        runner.withBean(NostrRelayPublisher.class, () -> publisher)
                .withBean(DefaultEventValidator.class, () -> validator)
                .withBean("nostrRelayWebSocketFilter", FilterRegistrationBean.class, () -> filter)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(NostrRelayPublisher.class)).isSameAs(publisher);
                    assertThat(context.getBean(DefaultEventValidator.class)).isSameAs(validator);
                    assertThat(context.getBean("nostrRelayWebSocketFilter")).isSameAs(filter);
                });
    }

    @Test
    void itShouldNotGetInTheWayOfWebSocketHandlersOfTheApplication() {
        runner.withUserConfiguration(OwnWebSocketHandler.class).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(context.getBean(ChatHandler.class).handler()).isSameAs(context.getBean("chat"));
        });
    }

    @Test
    void itShouldNotPublishHalfOfAnEvent() {
        Signer signer = SimpleSigner.random();
        Event note = MoreEvents.createFinalizedTextNote(signer, "GM");
        Event metadata = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "{}").setKind(0));
        Event deletion = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "").setKind(5)
                .addTags(MoreTags.named("e", EventId.of(note).toHex())));
        WebApplicationContextRunner memory = runner.withPropertyValues("org.tbk.nostr.store.enabled=false");

        // nobody else would do more with them
        memory.withBean(MemoryNostrSupport.class).run(context -> {
            NostrRelayPublisher publisher = context.getBean(NostrRelayPublisher.class);
            assertThat(publisher.publish(metadata).getSuccess()).isTrue();
            assertThat(publisher.publish(deletion).getSuccess()).isTrue();
        });
        memory.withBean(MemoryNostrSupport.class)
                .withBean(Nip1Support.class, () -> mock(Nip1Support.class))
                .withBean(Nip9Support.class, () -> mock(Nip9Support.class))
                .run(context -> {
                    NostrRelayPublisher publisher = context.getBean(NostrRelayPublisher.class);
                    assertThat(publisher.publish(note).getSuccess()).isTrue();
                    assertThat(publisher.publish(metadata).getMessage()).startsWith("unsupported:").contains("NostrRelayPublisher");
                    assertThat(publisher.publish(deletion).getMessage()).startsWith("unsupported:").contains("NostrRelayPublisher");
                });
    }

    @Test
    void itShouldPublishAllEventsOfTheStoreToAnEventStreamOfTheApplication() {
        Signer signer = SimpleSigner.random();
        Event note = MoreEvents.createFinalizedTextNote(signer, "GM");
        Event metadata = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "{}").setKind(0));
        Event expiring = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "GM")
                .addTags(MoreTags.expiration(Instant.now().plusSeconds(60))));
        Event deletion = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "").setKind(5)
                .addTags(MoreTags.named("e", EventId.of(note).toHex())));

        runner.withBean(SimpleEventStreamSupport.class).run(context -> {
            NostrRelayPublisher publisher = context.getBean(NostrRelayPublisher.class);
            for (Event event : List.of(note, metadata, expiring, deletion)) {
                assertThat(publisher.publish(event)).returns(true, OkResponse::getSuccess);
            }
            assertThat(context.getBean(EventStore.class).query(Filter.newBuilder().build()))
                    .extracting(it -> it.toEvent().getId())
                    .containsExactlyInAnyOrder(metadata.getId(), expiring.getId(), deletion.getId());
        });
    }

    /**
     * Writes down what subscribers would get.
     */
    private static SubscriptionSupport subscriptions(List<Event> passedOn) {
        SubscriptionSupport subscriptions = mock(SubscriptionSupport.class);
        when(subscriptions.findMatching(any())).thenAnswer(it -> {
            passedOn.add(it.getArgument(0));
            return Flux.empty();
        });
        return subscriptions;
    }

    private void publishInTransactions(WebApplicationContextRunner application, Consumer<List<Event>> passedOnBeforeCommit,
                                       Consumer<List<Event>> passedOnAtTheEnd) {
        DataSource dataSource = new DriverManagerDataSource("jdbc:sqlite:" + directory.resolve("app.db"));
        TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        List<Event> passedOn = new ArrayList<>();
        application.withPropertyValues("org.tbk.nostr.store.url=")
                .withBean(DataSource.class, () -> dataSource)
                .withBean(SubscriptionSupport.class, () -> subscriptions(passedOn))
                .run(context -> {
                    NostrRelayPublisher publisher = context.getBean(NostrRelayPublisher.class);
                    for (Event event : List.of(rolledBack, committed)) {
                        transaction.executeWithoutResult(status -> {
                            assertThat(publisher.publish(event).getSuccess()).isTrue();
                            if (event.equals(rolledBack)) {
                                status.setRollbackOnly();
                            } else {
                                passedOnBeforeCommit.accept(passedOn);
                            }
                        });
                    }
                    passedOnAtTheEnd.accept(passedOn);
                });
    }

    @Test
    void itShouldPassOnEventsAfterTheCommitOnly() {
        publishInTransactions(runner,
                passedOn -> assertThat(passedOn).isEmpty(),
                passedOn -> assertThat(passedOn).containsExactly(committed));
    }

    @Test
    void itShouldPassOnEventsAtOnceWithAnEventStreamOfTheApplication() {
        publishInTransactions(runner.withBean(SimpleEventStreamSupport.class),
                passedOn -> assertThat(passedOn).containsExactly(rolledBack, committed),
                passedOn -> assertThat(passedOn).containsExactly(rolledBack, committed));
    }
}
