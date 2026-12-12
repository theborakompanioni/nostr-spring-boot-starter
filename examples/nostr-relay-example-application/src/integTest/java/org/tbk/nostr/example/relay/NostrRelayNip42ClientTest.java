package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.client.Authenticator;
import org.tbk.nostr.client.NostrClientService;
import org.tbk.nostr.client.SimpleNostrClientService;
import org.tbk.nostr.client.SubscriptionClosedException;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.relay.NostrRequestContext;
import org.tbk.nostr.relay.NostrWebSocketSession;
import org.tbk.nostr.relay.handler.CountRequestHandler;
import org.tbk.nostr.relay.nip42.Nip42Support;
import org.tbk.nostr.relay.nip42.impl.SimpleNip42Support;
import org.tbk.nostr.util.MoreEvents;
import org.tbk.nostr.util.MoreSubscriptionIds;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Verifies the authentication of the client (NIP-42) against this relay, which requires it for every request.
 * COUNT is answered with a fixed count, as the relay does not support it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = {NostrRelayTestConfig.class, NostrRelayNip42ClientTest.RequireAuthentication.class})
@ActiveProfiles({"test", "nip42-test"})
class NostrRelayNip42ClientTest {

    private static final long fixedCount = 42;

    @TestConfiguration(proxyBeanMethods = false)
    static class RequireAuthentication {
        @Bean
        CountRequestHandler fixedCountRequestHandler() {
            return (context, count) -> context.add(Response.newBuilder()
                    .setCount(CountResponse.newBuilder()
                            .setSubscriptionId(count.getId())
                            .setResult(CountResult.newBuilder().setCount(fixedCount)))
                    .build());
        }

        @Bean
        Nip42Support nip42Support() {
            SimpleNip42Support delegate = new SimpleNip42Support();
            return new Nip42Support() {
                @Override
                public String createNewChallenge(NostrWebSocketSession session) {
                    return delegate.createNewChallenge(session);
                }

                @Override
                public Mono<Boolean> requiresAuthentication(NostrRequestContext context, Request request) {
                    return Mono.just(switch (request.getKindCase()) {
                        case EVENT, REQ, COUNT -> true;
                        default -> false;
                    });
                }

                @Override
                public Mono<NostrAuthentication> attemptAuthentication(NostrRequestContext context, Event authEvent) {
                    return delegate.attemptAuthentication(context, authEvent);
                }
            };
        }
    }

    @Autowired
    private RelayUri relayUri;

    private final Signer signer = SimpleSigner.random();

    private SimpleNostrClientService sut;

    @AfterEach
    void tearDown() throws Exception {
        if (sut != null) {
            sut.stopAsync().awaitTerminated(10, TimeUnit.SECONDS);
        }
    }

    private SimpleNostrClientService start(SimpleNostrClientService.Builder builder) {
        SimpleNostrClientService client = builder.onCloseHandler((service, status) -> {
        }).build();
        client.startAsync().awaitRunning();
        return client;
    }

    private SimpleNostrClientService startAuthenticating() {
        return start(SimpleNostrClientService.builder(relayUri).authenticator(Authenticator.of(signer)));
    }

    private Event note(String content) {
        return MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), content));
    }

    private ReqRequest byAuthor() {
        return ReqRequest.newBuilder()
                .setId(MoreSubscriptionIds.random().getId())
                .addFilters(Filter.newBuilder()
                        .setAuthors(IdList.newBuilder().addValues(com.google.protobuf.ByteString.fromHex(signer.getPublicKey().value.toHex())))
                        .build())
                .build();
    }

    private static NostrClientService.SubscribeOptions keepOpen() {
        return NostrClientService.SubscribeOptions.builder()
                .closeOnEndOfStream(false)
                .build();
    }

    @Test
    void itShouldPassRefusalOnWithoutAuthenticator() {
        sut = start(SimpleNostrClientService.builder(relayUri));

        OkResponse ok = sut.send(note("GM")).block(Duration.ofSeconds(5));

        assertThat(ok.getSuccess(), is(false));
        assertThat(ok.getMessage(), startsWith("auth-required:"));
    }

    @Test
    void itShouldPublishAfterAuthenticating() {
        sut = startAuthenticating();

        OkResponse ok = sut.send(note("GM")).block(Duration.ofSeconds(5));

        assertThat(ok.getSuccess(), is(true));
    }

    @Test
    void itShouldSubscribeAfterAuthenticating() throws Exception {
        Event event = note("GM");
        SimpleNostrClientService publisher = startAuthenticating();
        try {
            assertThat(publisher.send(event).block(Duration.ofSeconds(5)).getSuccess(), is(true));
        } finally {
            publisher.stopAsync().awaitTerminated(10, TimeUnit.SECONDS);
        }

        // the REQ is the first request on its connection: the relay refuses it with auth-required
        sut = startAuthenticating();
        List<Event> events = sut.subscribeToEvents(byAuthor())
                .collectList()
                .block(Duration.ofSeconds(5));

        assertThat(events, contains(event));
    }

    @Test
    void itShouldCountAfterAuthenticating() {
        sut = startAuthenticating();

        CountResult count = sut.count(CountRequest.newBuilder()
                        .setId(MoreSubscriptionIds.random().getId())
                        .addAllFilters(byAuthor().getFiltersList())
                        .build())
                .block(Duration.ofSeconds(5));

        assertThat(count.getCount(), is(fixedCount));
    }

    @Test
    void itShouldFailCountWithoutAuthenticator() {
        sut = start(SimpleNostrClientService.builder(relayUri));

        Mono<CountResult> count = sut.count(CountRequest.newBuilder()
                .setId(MoreSubscriptionIds.random().getId())
                .addAllFilters(byAuthor().getFiltersList())
                .build());

        SubscriptionClosedException e = assertThrows(SubscriptionClosedException.class,
                () -> count.block(Duration.ofSeconds(5)));
        assertThat(e.getPrefix(), is("auth-required"));
    }

    @Test
    void itShouldAuthenticateAgainAfterReconnect() {
        sut = startAuthenticating();
        List<Event> received = new CopyOnWriteArrayList<>();
        sut.subscribeToEvents(byAuthor(), keepOpen()).subscribe(received::add);
        Event before = note("before reconnect");
        assertThat(sut.send(before).block(Duration.ofSeconds(5)).getSuccess(), is(true));
        await().atMost(Duration.ofSeconds(5)).until(() -> received.contains(before));

        // the relay forgets the authentication with the connection
        assertThat(sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)), is(true));

        Event after = note("after reconnect");
        assertThat(sut.send(after).block(Duration.ofSeconds(5)).getSuccess(), is(true));
        await().atMost(Duration.ofSeconds(5)).until(() -> received.contains(after));
    }
}
