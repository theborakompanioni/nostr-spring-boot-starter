package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.util.MoreEvents;

import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

/**
 * Verifies (on a real servlet container) that large messages are accepted up to the max message length, that longer
 * messages are refused with a response (instead of closing the connection), and that idle sessions are sent pings.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "org.tbk.nostr.relay.ping-interval=1s",
        // leaves a pong 4s to arrive, i.e. headroom for slow machines (e.g. gc pauses on ci)
        "org.tbk.nostr.relay.idle-timeout=5s",
})
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "sqlite-test"})
class NostrRelayWebSocketLimitsTest {

    private static final int MAX_MESSAGE_LENGTH = 512 * 1024;

    @Autowired
    private RelayUri relayUri;

    private final Signer signer = SimpleSigner.random();

    // larger than the container's message buffer (64 KiB), i.e. received in fragments
    @Test
    void itShouldAcceptLargeEvent() {
        Event event = MoreEvents.createFinalizedTextNote(signer, "x".repeat(200_000));

        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            OkResponse ok = client.send(event).next(Response::hasOk).getOk();

            assertThat(ok.getMessage(), ok.getSuccess(), is(true));
            assertThat(ok.getEventId(), is(event.getId()));
        }
    }

    // NIP-01: "OK messages MUST be sent in response to EVENT messages"
    @Test
    void itShouldRefuseTooLargeEventWithOk() {
        Event event = MoreEvents.createFinalizedTextNote(signer, "x".repeat(MAX_MESSAGE_LENGTH));

        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            OkResponse ok = client.send(event).next(Response::hasOk).getOk();

            assertThat(ok.getSuccess(), is(false));
            assertThat(ok.getEventId(), is(event.getId()));
            assertThat(ok.getMessage(), startsWith("invalid: Message is too large. Maximum length is %d".formatted(MAX_MESSAGE_LENGTH)));

            // the connection is still usable
            Event small = MoreEvents.createFinalizedTextNote(signer, "GM");
            OkResponse smallOk = client.send(small).next(Response::hasOk).getOk();
            assertThat(smallOk.getMessage(), smallOk.getSuccess(), is(true));
        }
    }

    // NIP-01: "CLOSED messages MUST be sent in response to a REQ when the relay refuses to fulfill it"
    @Test
    void itShouldRefuseTooLargeReqWithClosed() {
        String message = "[\"REQ\",\"too-large\",{\"#t\":[\"%s\"]}]".formatted("x".repeat(MAX_MESSAGE_LENGTH));

        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            Response response = client.send(message).next(it -> it.hasClosed() || it.hasEose() || it.hasNotice());

            assertThat(response.hasClosed(), is(true));
            assertThat(response.getClosed().getSubscriptionId(), is("too-large"));
            assertThat(response.getClosed().getMessage(), startsWith("invalid: Message is too large."));
        }
    }

    @Test
    void itShouldPingIdleSessionsAndKeepThemOpen() throws Exception {
        AtomicInteger pings = new AtomicInteger();
        CompletableFuture<Integer> closed = new CompletableFuture<>();

        // the JDK client answers pings with pongs automatically
        WebSocket webSocket = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(relayUri.getUri(), new WebSocket.Listener() {
                    @Override
                    public CompletionStage<?> onPing(WebSocket webSocket, ByteBuffer message) {
                        pings.incrementAndGet();
                        webSocket.request(1);
                        return null;
                    }

                    @Override
                    public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                        closed.complete(statusCode);
                        return null;
                    }
                })
                .get(10, TimeUnit.SECONDS);

        try {
            // longer than the idle timeout
            Thread.sleep(Duration.ofSeconds(7));

            assertThat(pings.get(), is(greaterThanOrEqualTo(2)));
            assertThat("session is still open", closed.isDone(), is(false));
        } finally {
            webSocket.sendClose(WebSocket.NORMAL_CLOSURE, "").get(10, TimeUnit.SECONDS);
        }
    }
}
