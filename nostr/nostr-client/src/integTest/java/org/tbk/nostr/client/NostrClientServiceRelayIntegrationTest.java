package org.tbk.nostr.client;

import com.google.protobuf.ByteString;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.socket.PongMessage;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.WebSocketClient;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.WebSocketHandlerDecorator;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.base.SubscriptionId;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.*;
import org.tbk.nostr.util.MoreEvents;
import org.tbk.nostr.util.MoreSubscriptionIds;
import reactor.core.Disposable;
import reactor.test.subscriber.TestSubscriber;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

/**
 * Verifies the client against a real relay (nostr-rs-relay, see docker compose file in application-test.yml).
 */
@SpringBootTest
@ActiveProfiles("test")
class NostrClientServiceRelayIntegrationTest {

    @Autowired
    private RelayUri relayUri;

    private final AtomicInteger connections = new AtomicInteger();

    private final AtomicInteger pongs = new AtomicInteger();

    private SimpleNostrClientService sut;

    @AfterEach
    void tearDown() throws Exception {
        if (sut != null) {
            sut.stopAsync().awaitTerminated(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void itShouldEmitOkOfRelayOnSend() {
        sut = start(SimpleNostrClientService.builder(relayUri));

        Event event = MoreEvents.createFinalizedTextNote(SimpleSigner.random(), "GM");
        OkResponse ok = sut.send(event).block(Duration.ofSeconds(5));

        assertThat(ok, is(notNullValue()));
        assertThat(ok.getEventId(), is(event.getId()));
        assertThat(ok.getSuccess(), is(true));
    }

    @Test
    void itShouldEmitRefusalOfRelayOnSend() {
        sut = start(SimpleNostrClientService.builder(relayUri));

        Event valid = MoreEvents.createFinalizedTextNote(SimpleSigner.random(), "GM");
        Event invalid = valid.toBuilder().setContent("tampered").build();
        OkResponse ok = sut.send(invalid).block(Duration.ofSeconds(5));

        assertThat(ok, is(notNullValue()));
        assertThat(ok.getSuccess(), is(false));
        assertThat(ok.getMessage(), startsWith("invalid:"));
    }

    @Test
    void itShouldKeepIdleConnectionAsRelayAnswersPings() {
        sut = start(SimpleNostrClientService.builder(relayUri)
                .heartbeatInterval(Duration.ofMillis(100))
                .heartbeatTimeout(Duration.ofMillis(300)));

        // without pongs, the connection would be closed as lost and reconnected
        await().during(Duration.ofSeconds(2)).atMost(Duration.ofSeconds(3)).until(connections::get, is(1));
        // the relay answers pings while idle
        await().atMost(Duration.ofSeconds(5)).until(pongs::get, greaterThan(5));
        assertThat(connections.get(), is(1));
        assertThat(sut.isConnected(), is(true));
    }

    @Test
    void itShouldReconnectOnceAndKeepSubscriptions() {
        sut = start(SimpleNostrClientService.builder(relayUri)
                .onCloseHandler(new ReconnectOnClose(Duration.ofMillis(100))));

        Signer signer = SimpleSigner.random();
        List<Event> received = new CopyOnWriteArrayList<>();
        Disposable subscription = sut.subscribeToEvents(byAuthor(signer), keepOpen()).subscribe(received::add);
        try {
            assertThat(sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(10)), is(true));

            // closing the previous session must not be taken for a lost connection
            await().during(Duration.ofSeconds(1)).atMost(Duration.ofSeconds(3)).until(connections::get, is(2));

            Event event = MoreEvents.createFinalizedTextNote(signer, "after reconnect");
            assertThat(sut.send(event).block(Duration.ofSeconds(5)).getSuccess(), is(true));

            await().atMost(Duration.ofSeconds(5)).until(() -> received.contains(event));
        } finally {
            subscription.dispose();
        }
    }

    @Test
    void itShouldEndOverflowingSubscriptionAndKeepOthersRunning() {
        int bufferSize = 4;
        sut = start(SimpleNostrClientService.builder(relayUri).bufferSize(bufferSize));

        Signer signer = SimpleSigner.random();
        TestSubscriber<Response> slow = TestSubscriber.<Response>builder().initialRequest(0).build();
        sut.subscribe(byAuthor(signer), keepOpen()).subscribe(slow);
        TestSubscriber<Event> other = TestSubscriber.create();
        sut.subscribeToEvents(byAuthor(signer), keepOpen()).subscribe(other);

        for (int i = 0; i < 2 * bufferSize; i++) {
            Event event = MoreEvents.createFinalizedTextNote(signer, "note " + i);
            assertThat(sut.send(event).block(Duration.ofSeconds(5)).getSuccess(), is(true));
        }

        await().atMost(Duration.ofSeconds(5)).until(() -> other.getReceivedOnNext().size() == 2 * bufferSize);
        slow.request(Long.MAX_VALUE);
        await().atMost(Duration.ofSeconds(5)).until(slow::isTerminated);
        assertThat(slow.expectTerminalError(), isA(SlowConsumerException.class));
        assertThat(other.isTerminated(), is(false));
    }

    /**
     * nostr-rs-relay does not support NIP-45 (it answers with a {@code NOTICE}): the caller's timeout ends the count.
     */
    @Test
    void itShouldTimeOutCountIfRelayDoesNotSupportIt() {
        sut = start(SimpleNostrClientService.builder(relayUri));

        Signer signer = SimpleSigner.random();
        for (int i = 0; i < 2; i++) {
            Event event = MoreEvents.createFinalizedTextNote(signer, "note " + i);
            assertThat(sut.send(event).block(Duration.ofSeconds(5)).getSuccess(), is(true));
        }

        ReqRequest byAuthor = byAuthor(signer);
        TestSubscriber<CountResult> count = TestSubscriber.create();
        sut.count(CountRequest.newBuilder()
                        .setId(byAuthor.getId())
                        .addAllFilters(byAuthor.getFiltersList())
                        .build())
                .timeout(Duration.ofSeconds(1))
                .subscribe(count);

        await().atMost(Duration.ofSeconds(5)).until(count::isTerminated);
        assertThat(count.expectTerminalError(), isA(TimeoutException.class));

        Event after = MoreEvents.createFinalizedTextNote(signer, "after count");
        assertThat(sut.send(after).block(Duration.ofSeconds(5)).getSuccess(), is(true));
    }

    private SimpleNostrClientService start(SimpleNostrClientService.Builder builder) {
        SimpleNostrClientService service = builder.webSocketClient(countingConnections(new StandardWebSocketClient())).build();
        service.startAsync().awaitRunning();
        return service;
    }

    private WebSocketClient countingConnections(WebSocketClient delegate) {
        return new WebSocketClient() {
            @Override
            public CompletableFuture<WebSocketSession> execute(WebSocketHandler handler, String uriTemplate, Object... uriVars) {
                connections.incrementAndGet();
                return delegate.execute(countingPongs(handler), uriTemplate, uriVars);
            }

            @Override
            public CompletableFuture<WebSocketSession> execute(WebSocketHandler handler, WebSocketHttpHeaders headers, URI uri) {
                connections.incrementAndGet();
                return delegate.execute(countingPongs(handler), headers, uri);
            }
        };
    }

    private WebSocketHandler countingPongs(WebSocketHandler delegate) {
        return new WebSocketHandlerDecorator(delegate) {
            @Override
            public void handleMessage(WebSocketSession session, WebSocketMessage<?> message) throws Exception {
                if (message instanceof PongMessage) {
                    pongs.incrementAndGet();
                }
                super.handleMessage(session, message);
            }
        };
    }

    private static ReqRequest byAuthor(Signer signer) {
        SubscriptionId id = MoreSubscriptionIds.random();
        return ReqRequest.newBuilder()
                .setId(id.getId())
                .addFilters(Filter.newBuilder()
                        .setAuthors(IdList.newBuilder().addValues(ByteString.fromHex(signer.getPublicKey().value.toHex())))
                        .build())
                .build();
    }

    private static NostrClientService.SubscribeOptions keepOpen() {
        return NostrClientService.SubscribeOptions.builder()
                .closeOnEndOfStream(false)
                .build();
    }
}
