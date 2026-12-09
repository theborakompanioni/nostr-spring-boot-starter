package org.tbk.nostr.example.relay;

import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.proto.TagValue;
import org.tbk.nostr.util.MoreEvents;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.lessThan;
import static org.hamcrest.Matchers.oneOf;

/**
 * Verifies (on a real servlet container) that a client not reading its messages does not block publishers, and that
 * its session is closed once too many messages are buffered for it.
 */
@Slf4j
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "spec-test"})
class NostrRelaySlowClientTest {

    private static final String TAG_VALUE = "slow-client-" + System.nanoTime();

    @Autowired
    private RelayUri relayUri;

    @Test
    void itShouldNotBlockPublishersAndCloseSessionOfClientNotReading() throws Exception {
        CompletableFuture<Integer> closeCode = new CompletableFuture<>();
        AtomicLong received = new AtomicLong();

        // a client that does not read anything after the connection has been opened
        WebSocket slow = HttpClient.newHttpClient().newWebSocketBuilder()
                .buildAsync(relayUri.getUri(), new WebSocket.Listener() {
                    @Override
                    public void onOpen(WebSocket webSocket) {
                        // intentionally not requesting any messages
                    }

                    @Override
                    public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
                        received.addAndGet(data.length());
                        webSocket.request(1);
                        return null;
                    }

                    @Override
                    public CompletionStage<?> onBinary(WebSocket webSocket, ByteBuffer data, boolean last) {
                        webSocket.request(1);
                        return null;
                    }

                    @Override
                    public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
                        log.info("slow client closed: {} {}", statusCode, reason);
                        closeCode.complete(statusCode);
                        return null;
                    }

                    @Override
                    public void onError(WebSocket webSocket, Throwable error) {
                        log.info("slow client error: {}", error.toString());
                        // the jdk client reports 1006 via onClose only on a clean EOF: a connection torn down by
                        // the server (e.g. reset) surfaces as an IOException here, which is an abnormal closure too.
                        // an EOF read while the client has no outstanding demand (e.g. right after buffered messages)
                        // surfaces as an InternalError of the jdk client (TransportImpl#acknowledgeReception)
                        if (error instanceof IOException || isEofWithoutDemand(error)) {
                            closeCode.complete(1006);
                        } else {
                            closeCode.completeExceptionally(error);
                        }
                    }
                })
                .get(10, TimeUnit.SECONDS);

        int subscriptions = 40;
        for (int i = 0; i < subscriptions; i++) {
            slow.sendText("[\"REQ\",\"sub%d\",{\"#t\":[\"%s\"],\"limit\":0}]".formatted(i, TAG_VALUE), true)
                    .get(10, TimeUnit.SECONDS);
        }
        Thread.sleep(1_000);

        Signer signer = SimpleSigner.random();
        String content = "x".repeat(7_000);
        long maxOkMillis = 0;
        int published = 0;
        try (RawNostrClient publisher = RawNostrClient.connect(relayUri)) {
            // ~280 KiB per event for the slow client: ~56 MiB in total, far beyond any socket buffer + 4 MiB
            for (int i = 0; i < 200; i++) {
                Event event = MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), content + i)
                        .addTags(TagValue.newBuilder().setName("t").addValues(TAG_VALUE).build()));
                long start = System.nanoTime();
                publisher.send(event);
                OkResponse ok = publisher.next(Response::hasOk).getOk();
                long millis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
                maxOkMillis = Math.max(maxOkMillis, millis);
                assertThat(ok.getMessage(), ok.getSuccess(), is(true));
                published++;
            }
        }
        log.info("published {} events, max OK latency {} ms", published, maxOkMillis);

        // start reading: the session has been closed. the close frame (1008) cannot be delivered while the socket
        // buffer of the client might be full, hence the client can also see an abnormal closure (1006)
        slow.request(Long.MAX_VALUE);
        Integer code = closeCode.get(60, TimeUnit.SECONDS);
        log.info("slow client: close code {}, received {} chars", code, received.get());

        // a publisher would be blocked (for the send timeout of the container) if sending waited for the slow client
        assertThat(maxOkMillis, is(lessThan(Duration.ofSeconds(5).toMillis())));
        assertThat(code, is(oneOf(1006, 1008)));
        // only a fraction of the ~56 MiB has been received: messages have been discarded when closing the session
        assertThat(received.get(), is(lessThan(16L * 1024 * 1024)));
    }

    private static boolean isEofWithoutDemand(Throwable error) {
        if (!(error instanceof InternalError)) {
            return false;
        }
        StackTraceElement[] stackTrace = error.getStackTrace();
        return stackTrace.length > 0
                && "jdk.internal.net.http.websocket.TransportImpl".equals(stackTrace[0].getClassName())
                && "acknowledgeReception".equals(stackTrace[0].getMethodName());
    }
}
