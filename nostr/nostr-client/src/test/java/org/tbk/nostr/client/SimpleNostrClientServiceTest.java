package org.tbk.nostr.client;

import ch.qos.logback.classic.Level;
import com.google.common.util.concurrent.Service;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.http.HttpHeaders;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import com.google.protobuf.ByteString;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.nips.Nip42;
import org.tbk.nostr.base.SubscriptionId;
import org.tbk.nostr.proto.*;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;
import reactor.test.subscriber.TestSubscriber;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.UnaryOperator;
import java.util.stream.IntStream;

import static org.awaitility.Awaitility.await;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.tbk.nostr.client.Messages.*;

/**
 * Responses are pushed into the client by a {@link FakeWebSocketClient}. Unless stated otherwise, they are delivered
 * on {@link Schedulers#immediate()}, i.e. synchronously, and slow consumers are simulated by consumers that do not
 * request responses: most tests do not depend on timing.
 */
@Timeout(value = 20, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class SimpleNostrClientServiceTest {
    private static final RelayUri relayUri = RelayUri.parse("ws://localhost:7000");

    private static final int bufferSize = 16;

    private static final OnCloseHandler noopOnCloseHandler = (service, status) -> {
    };

    private static final OnCloseHandler reconnectImmediately = (service, status) -> service.reconnect(Duration.ZERO).subscribe();

    private final FakeWebSocketClient client = new FakeWebSocketClient();

    private final CountDownLatch releaseBlockedConsumers = new CountDownLatch(1);

    private SimpleNostrClientService sut;

    @AfterEach
    void tearDown() throws Exception {
        releaseBlockedConsumers.countDown();
        client.resumeSends();
        // a stalled connect ignores interrupts: it would keep the (non-daemon) connection thread alive
        client.resumeConnect();
        if (sut != null) {
            sut.stopAsync().awaitTerminated(10, TimeUnit.SECONDS);
        }
    }

    @Nested
    class Routing {

        @Test
        void itShouldDeliverOnlyResponsesOfTheSubscriptionToSubscribers() {
            start();

            TestSubscriber<Response> a = subscribe(sut.subscribe(req("a"), keepOpen()));
            TestSubscriber<Response> b = subscribe(sut.subscribe(req("b"), keepOpen()));

            Event eventA = note("a");
            Event eventB = note("b");
            client.receive(event("a", eventA));
            client.receive(event("b", eventB));
            client.receive(notice("hello"));
            client.receive(ok(eventA, true, ""));
            client.receive(auth("challenge"));
            client.receive(count("b", 21));
            client.receive(eose("a"));
            client.receive(eose("b"));

            assertThat(a.getReceivedOnNext(), contains(event("a", eventA), eose("a")));
            assertThat(b.getReceivedOnNext(), contains(event("b", eventB), count("b", 21), eose("b")));
        }

        @Test
        void itShouldDeliverAllResponsesInOrderToAttachedConsumers() {
            start();

            TestSubscriber<Response> attached = subscribe(sut.attach());

            Event eventA = note("a");
            List<Response> responses = List.of(
                    event("a", eventA),
                    notice("hello"),
                    ok(eventA, false, "blocked: test"),
                    auth("challenge"),
                    count("b", 1),
                    closed("b", "error: test"),
                    eose("a")
            );
            responses.forEach(client::receive);

            assertThat(attached.getReceivedOnNext(), is(responses));
            assertThat(attached.isTerminated(), is(false));
        }

        @Test
        void itShouldDeliverResponsesToEveryConsumerOfASubscription() {
            start();

            TestSubscriber<Response> subscriber = subscribe(sut.subscribe(req("a"), keepOpen()));
            TestSubscriber<Response> attached = subscribe(sut.attachTo(SubscriptionId.of("a")));

            client.receive(event("a", note("a")));

            assertThat(subscriber.getReceivedOnNext(), hasSize(1));
            assertThat(attached.getReceivedOnNext(), hasSize(1));
        }

        @Test
        void itShouldDeliverResponsesToConsumersAttachedToUnknownSubscriptions() {
            start();

            TestSubscriber<Response> attached = subscribe(sut.attachTo(SubscriptionId.of("a")));

            client.receive(event("a", note("a")));
            client.receive(eose("a"));

            assertThat(attached.getReceivedOnNext(), hasSize(2));
            assertThat("no subscription to end on EOSE", attached.isTerminated(), is(false));
            assertThat(sentCloseIds(), is(empty()));
        }

        @Test
        void itShouldDeliverResponsesWithInvalidSubscriptionIdOnlyToAttachedConsumers() {
            start();

            TestSubscriber<Response> attached = subscribe(sut.attach());

            Response invalid = eose("x".repeat(65));
            client.receive(invalid);
            client.receive(eose(""));
            client.receive(notice("after"));

            assertThat(attached.getReceivedOnNext(), contains(invalid, eose(""), notice("after")));
        }

        @Test
        void itShouldSkipUnreadableMessages() {
            start();

            TestSubscriber<Response> attached = subscribe(sut.attach());
            TestSubscriber<Response> a = subscribe(sut.subscribe(req("a")));

            assertDoesNotThrow(() -> {
                client.receive("not json");
                client.receive("[\"EVENT\",\"a\",{\"id\":\"invalid\"}]");
                client.receive("[\"EOSE\"]");
            });
            client.receive(eose("a"));

            assertThat(attached.isTerminated(), is(false));
            assertThat(attached.getReceivedOnNext(), contains(eose("a")));
            assertThat(a.getReceivedOnNext(), contains(eose("a")));
        }

        @Test
        void itShouldWarnOnlyOnceAboutUnreadableMessagesOfAConnection() {
            start();
            try (CapturedLogs logs = CapturedLogs.of(SimpleNostrClientService.class)) {
                for (int i = 0; i < 100; i++) {
                    client.receive("not json " + i);
                }
                assertThat(logs.messages(Level.WARN), hasSize(1));
                assertThat(logs.messages(Level.DEBUG), hasSize(99));

                assertThat(sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)), is(true));
                client.receive("not json");
                assertThat("every connection warns once", logs.messages(Level.WARN), hasSize(2));
            }
        }

        @Test
        void itShouldNotLetRelayForgeLogLinesWithUnreadableMessages() {
            start();
            try (CapturedLogs logs = CapturedLogs.of(SimpleNostrClientService.class)) {
                client.receive("[\"EVENT\",\"a\n2026-12-09 WARN forged\r\",{\"id\":\"\n\"}]");
                client.receive("{\"line\n\": \"break\"");

                assertThat(logs.messages(Level.WARN), hasSize(1));
                assertThat(logs.messages(Level.DEBUG), hasSize(1));
                for (String message : logs.messages(Level.TRACE.toInt() + 1)) {
                    assertThat(message, not(containsString("\n")));
                    assertThat(message, not(containsString("\r")));
                }
            }
        }

        @Test
        void itShouldEscapeLineBreaksAndLimitLengthOfLoggedText() {
            assertThat(SimpleNostrClientService.loggable("a\r\nb"), is("a\\r\\nb"));
            assertThat(SimpleNostrClientService.loggable(null), is(""));
            assertThat(SimpleNostrClientService.loggable("x".repeat(256)), is("x".repeat(256)));
            assertThat(SimpleNostrClientService.loggable("x".repeat(100_000)), is("x".repeat(256) + "..."));
        }

        @Test
        void itShouldNotDeliverMessagesOfUnknownTypeToSubscribers() {
            start();

            TestSubscriber<Response> attached = subscribe(sut.attach());
            TestSubscriber<Response> a = subscribe(sut.subscribe(req("a")));

            // NIP-77: read as unknown message or skipped, depending on the version of nostr-proto
            assertDoesNotThrow(() -> client.receive("[\"NEG-MSG\",\"a\",\"6181\"]"));
            client.receive(eose("a"));

            assertThat(a.getReceivedOnNext(), contains(eose("a")));
            assertThat(attached.isTerminated(), is(false));
            assertThat(attached.getReceivedOnNext(), hasItem(eose("a")));
        }

        @Test
        void itShouldDeliverOnlyEventsWithValidSignatureToEventConsumers() {
            start();

            TestSubscriber<Event> events = subscribe(sut.subscribeToEvents(req("a")));
            TestSubscriber<Event> attachedEvents = subscribe(sut.attachToEvents(SubscriptionId.of("a")));

            Event valid = note("valid");
            Event invalid = valid.toBuilder().setContent("tampered").build();
            client.receive(event("a", invalid));
            client.receive(event("a", valid));
            client.receive(eose("a"));

            assertThat(events.getReceivedOnNext(), contains(valid));
            assertThat(events.isTerminatedComplete(), is(true));
            assertThat(attachedEvents.getReceivedOnNext(), contains(valid));
        }

        @Test
        void itShouldEndEventConsumersWithReasonOfRelayWhenRelayClosesSubscription() {
            start();

            TestSubscriber<Event> events = subscribe(sut.subscribeToEvents(req("a"), keepOpen()));
            TestSubscriber<Event> attachedEvents = subscribe(sut.attachToEvents(SubscriptionId.of("a")));

            Event valid = note("valid");
            client.receive(event("a", valid));
            client.receive(closed("a", "auth-required: we only serve authenticated users"));

            for (TestSubscriber<Event> consumer : List.of(events, attachedEvents)) {
                assertThat(consumer.getReceivedOnNext(), contains(valid));
                Throwable error = consumer.expectTerminalError();
                assertThat(error, isA(SubscriptionClosedException.class));
                SubscriptionClosedException closed = (SubscriptionClosedException) error;
                assertThat(closed.getSubscriptionId(), is(SubscriptionId.of("a")));
                assertThat(closed.getReason(), is("auth-required: we only serve authenticated users"));
                assertThat(closed.getPrefix(), is("auth-required"));
            }
            assertThat("the relay does not expect a CLOSE", sentCloseIds(), is(empty()));
            assertThat(sut.getSubscriptions().isEmpty(), is(true));
        }

        @Test
        void itShouldExposeEmptyPrefixIfReasonOfRelayHasNone() {
            start();

            TestSubscriber<Event> events = subscribe(sut.subscribeToEvents(req("a"), keepOpen()));
            client.receive(closed("a", ""));

            SubscriptionClosedException closed = (SubscriptionClosedException) events.expectTerminalError();
            assertThat(closed.getReason(), is(""));
            assertThat(closed.getPrefix(), is(""));
        }

        @Test
        void itShouldStopDeliveringWhenConsumerCancels() {
            start();

            TestSubscriber<Response> attached = TestSubscriber.builder().initialRequest(0).build();
            sut.attachTo(SubscriptionId.of("a")).subscribe(attached);
            attached.cancel();

            for (int i = 0; i < 10 * bufferSize; i++) {
                client.receive(event("a", note("a" + i)));
            }

            assertThat(attached.getReceivedOnNext(), is(empty()));
            assertThat("cancelled consumers do not overflow", sentCloseIds(), is(empty()));
        }
    }

    @Nested
    class SlowConsumers {

        @Test
        void itShouldNotDelayOtherSubscriptions() {
            start();

            TestSubscriber<Response> slow = subscribeWithoutDemand(sut.subscribe(req("a"), keepOpen()));
            TestSubscriber<Response> other = subscribe(sut.subscribe(req("b")));

            for (int i = 0; i < bufferSize; i++) {
                client.receive(event("a", note("a" + i)));
            }
            client.receive(event("b", note("b")));
            client.receive(eose("b"));

            assertThat(other.getReceivedOnNext(), hasSize(2));
            assertThat(other.isTerminatedComplete(), is(true));
            assertThat(slow.getReceivedOnNext(), is(empty()));
        }

        @Test
        void itShouldNotDelayOkOfSend() {
            start();

            subscribeWithoutDemand(sut.subscribe(req("a"), keepOpen()));
            subscribeWithoutDemand(sut.attach());
            Event event = note("GM");
            TestSubscriber<OkResponse> ok = subscribe(sut.send(event));

            for (int i = 0; i < bufferSize; i++) {
                client.receive(event("a", note("a" + i)));
            }
            client.receive(ok(event, true, ""));

            assertThat(ok.getReceivedOnNext(), contains(ok(event, true, "").getOk()));
        }

        @Test
        void itShouldNotDelaySubscriptionsWhenAnAttachedConsumerIsSlow() {
            start();

            subscribeWithoutDemand(sut.attach());
            TestSubscriber<Response> other = subscribe(sut.subscribe(req("b")));

            for (int i = 0; i < bufferSize; i++) {
                client.receive(notice("notice " + i));
            }
            client.receive(eose("b"));

            assertThat(other.isTerminatedComplete(), is(true));
        }

        @Test
        void itShouldNotDelayClosingOtherSubscriptions() {
            start();

            subscribeWithoutDemand(sut.subscribe(req("a"), keepOpen()));
            TestSubscriber<Response> other = subscribe(sut.subscribe(req("b"), keepOpen()));

            for (int i = 0; i < bufferSize; i++) {
                client.receive(event("a", note("a" + i)));
            }
            sut.close(SubscriptionId.of("b")).block(Duration.ofSeconds(5));

            assertThat(other.isTerminatedComplete(), is(true));
            assertThat(sentCloseIds(), contains("b"));
        }
    }

    /**
     * Consumers that block their thread, delivered on the default scheduler.
     */
    @Nested
    class BlockingConsumers {

        @Test
        void itShouldNotDelayOtherSubscriptions() {
            start(b -> b.deliveryScheduler(Schedulers.boundedElastic()));

            sut.subscribe(req("a"), keepOpen()).subscribe(it -> blockUntilReleased());
            TestSubscriber<Response> other = subscribe(sut.subscribe(req("b")));

            for (int i = 0; i < 10 * bufferSize; i++) {
                client.receive(event("a", note("a" + i)));
            }
            client.receive(eose("b"));

            await().atMost(Duration.ofSeconds(5)).until(other::isTerminatedComplete);
        }

        /**
         * Documents why consumers must not block on a scheduler with a limited number of threads (like
         * {@link Schedulers#boundedElastic()}): consumers beyond the limit share threads.
         */
        @Test
        void itShouldStallConsumersSharingThreadWithBlockingConsumer() {
            reactor.core.scheduler.Scheduler singleThread = Schedulers.newBoundedElastic(1, Integer.MAX_VALUE, "single");
            try {
                start(b -> b.deliveryScheduler(singleThread));

                sut.attach().subscribe(it -> blockUntilReleased());
                TestSubscriber<Response> other = subscribe(sut.subscribe(req("b"), keepOpen()));
                client.receive(notice("blocks the consumer"));

                for (int i = 0; i <= bufferSize; i++) {
                    client.receive(event("b", note("b" + i)));
                }

                // the fast consumer overflowed, as its thread is blocked: its subscription has been closed ...
                assertThat(sentCloseIds(), contains("b"));
                assertThat(other.getReceivedOnNext(), is(empty()));

                // ... and it learns about it only when the blocking consumer releases the thread
                releaseBlockedConsumers.countDown();
                await().atMost(Duration.ofSeconds(5)).until(other::isTerminated);
                assertThat(other.expectTerminalError(), isA(SlowConsumerException.class));
            } finally {
                releaseBlockedConsumers.countDown();
                singleThread.dispose();
            }
        }

        @Test
        void itShouldNotStallConsumersOnVirtualThreadsWhileOneBlocks() {
            reactor.core.scheduler.Scheduler virtualThreads = Schedulers.fromExecutorService(
                    Executors.newVirtualThreadPerTaskExecutor(), "virtual");
            try {
                start(b -> b.deliveryScheduler(virtualThreads));

                sut.attach().subscribe(it -> blockUntilReleased());
                List<TestSubscriber<Response>> others = IntStream.range(0, 200)
                        .mapToObj(i -> subscribe(sut.subscribe(req("b" + i), keepOpen())))
                        .toList();
                client.receive(notice("blocks the consumer"));

                // at most a full buffer each: a healthy consumer must not overflow before its thread runs
                for (int i = 0; i < 200; i++) {
                    for (int j = 0; j < bufferSize; j++) {
                        client.receive(event("b" + i, note("b" + j)));
                    }
                }

                await().atMost(Duration.ofSeconds(10))
                        .until(() -> others.stream().allMatch(it -> it.getReceivedOnNext().size() == bufferSize));

                assertThat(others.stream().noneMatch(TestSubscriber::isTerminated), is(true));
            } finally {
                releaseBlockedConsumers.countDown();
                virtualThreads.dispose();
            }
        }

        @Test
        void itShouldNotDelayReconnect() {
            start(b -> b.deliveryScheduler(Schedulers.boundedElastic())
                    .onCloseHandler(reconnectImmediately));

            sut.attach().subscribe(it -> blockUntilReleased());
            client.receive(notice("blocks the consumer"));

            client.disconnect(CloseStatus.GOING_AWAY);

            await().atMost(Duration.ofSeconds(5)).until(() -> client.connectionCount() == 2);
        }

        @Test
        void itShouldNotDelayHeartbeats() {
            start(b -> b.deliveryScheduler(Schedulers.boundedElastic())
                    .heartbeatInterval(Duration.ofMillis(10)));

            sut.attach().subscribe(it -> blockUntilReleased());
            client.receive(notice("blocks the consumer"));
            int pingAttempts = client.pingAttempts();

            await().atMost(Duration.ofSeconds(5)).until(() -> client.pingAttempts() > pingAttempts);
        }
    }

    /**
     * Requests are written to the websocket by the client's connection thread, in the order they have been issued.
     */
    @Nested
    class Requests {

        @Test
        void itShouldSendRequestsInTheOrderTheyHaveBeenIssued() {
            start();
            subscribe(sut.subscribe(req("x"), keepOpen()));

            client.stallNextSend();
            sut.close(SubscriptionId.of("x")).subscribe(); // keeps the connection thread busy
            sut.subscribe(req("a"), keepOpen()).subscribe();
            Event event = note("ephemeral");
            sut.send(event).subscribe();
            sut.auth(event).subscribe();
            sut.count(CountRequest.newBuilder()
                    .setId("q")
                    .addFilters(Filter.newBuilder().setLimit(1).build())
                    .build()).subscribe();

            client.resumeSends();
            sut.awaitPendingRequests();

            // a relay does not deliver events (e.g. ephemeral ones) to subscriptions it has not received yet
            assertThat(client.sentRequests().stream().map(Request::getKindCase).toList(), contains(
                    Request.KindCase.REQ,
                    Request.KindCase.CLOSE,
                    Request.KindCase.REQ,
                    Request.KindCase.EVENT,
                    Request.KindCase.AUTH,
                    Request.KindCase.COUNT
            ));
        }

        @Test
        void itShouldNotBlockSenderWhileConnectionIsStalled() {
            start();
            client.stallSends();

            TestSubscriber<OkResponse> ok = TestSubscriber.create();
            assertTimeoutPreemptively(Duration.ofSeconds(1), () -> sut.send(note("GM")).subscribe(ok));
            assertTimeoutPreemptively(Duration.ofSeconds(1), () -> sut.auth(note("auth")).subscribe());

            client.resumeSends();
            sut.awaitPendingRequests();
            assertThat(client.sentRequests().stream().map(Request::getKindCase).toList(),
                    contains(Request.KindCase.EVENT, Request.KindCase.AUTH));
        }

        @Test
        void itShouldNotBlockReadingWhileClosingOnEndOfStream() throws Exception {
            start();

            TestSubscriber<Response> a = subscribe(sut.subscribe(req("a")));
            TestSubscriber<Response> b = subscribe(sut.subscribe(req("b"), keepOpen()));
            sut.awaitPendingRequests();
            client.stallSends();

            receiveWithin(Duration.ofSeconds(1), eose("a"));
            receiveWithin(Duration.ofSeconds(1), event("b", note("b")));

            assertThat(a.isTerminatedComplete(), is(true));
            assertThat(b.getReceivedOnNext(), hasSize(1));

            client.resumeSends();
            sut.awaitPendingRequests();
            assertThat(sentCloseIds(), contains("a"));
        }

        @Test
        void itShouldNotBlockReadingWhileClosingOverflowingSubscription() throws Exception {
            start();

            subscribeWithoutDemand(sut.subscribe(req("a"), keepOpen()));
            sut.awaitPendingRequests();
            client.stallSends();

            for (int i = 0; i < bufferSize + 1; i++) {
                receiveWithin(Duration.ofSeconds(1), event("a", note("a" + i)));
            }

            client.resumeSends();
            sut.awaitPendingRequests();
            assertThat(sentCloseIds(), contains("a"));
        }

        @Test
        void itShouldSendCloseBeforeResubscribingWithTheSameId() {
            start();

            TestSubscriber<Response> first = subscribe(sut.subscribe(req("a")));
            client.receive(eose("a"));
            assertThat(first.isTerminatedComplete(), is(true));
            subscribe(sut.subscribe(req("a")));
            sut.awaitPendingRequests();

            assertThat(client.sentRequests().stream().map(SimpleNostrClientServiceTest::describe).toList(),
                    contains("REQ a", "CLOSE a", "REQ a"));
            assertThat(sut.getSubscriptions().keySet(), contains(SubscriptionId.of("a")));
        }

        @Test
        void itShouldEndSubscriptionWhenReqCannotBeSent() {
            start();
            client.failSends();

            TestSubscriber<Response> a = subscribe(sut.subscribe(req("a")));
            sut.awaitPendingRequests();

            assertThat(a.expectTerminalError().getCause(), isA(java.io.IOException.class));
            assertThat(sut.getSubscriptions().isEmpty(), is(true));
        }

        @Test
        void itShouldCloseSubscriptionWhenConsumerCancels() {
            start();

            TestSubscriber<Response> a = subscribe(sut.subscribe(req("a"), keepOpen()));
            TestSubscriber<Response> attached = subscribe(sut.attachTo(SubscriptionId.of("a")));
            sut.awaitPendingRequests();

            a.cancel();
            sut.awaitPendingRequests();

            assertThat(sentCloseIds(), contains("a"));
            assertThat(sut.getSubscriptions().isEmpty(), is(true));
            assertThat(attached.isTerminatedComplete(), is(true));
        }

        @Test
        void itShouldCloseSubscriptionWhenConsumerTakesWhatItNeeds() {
            start();

            Event event = note("a");
            TestSubscriber<Event> first = subscribe(sut.subscribeToEvents(req("a"), keepOpen()).next());
            client.receive(event("a", event));
            sut.awaitPendingRequests();

            assertThat(first.getReceivedOnNext(), contains(event));
            assertThat(sentCloseIds(), contains("a"));
            assertThat(sut.getSubscriptions().isEmpty(), is(true));
        }

        @Test
        void itShouldNotOpenSubscriptionCancelledBeforeItsReqHasBeenSent() {
            start();
            client.stallSends();

            TestSubscriber<Response> a = TestSubscriber.create();
            sut.subscribe(req("a"), keepOpen()).subscribe(a);
            a.cancel();
            client.resumeSends();
            sut.awaitPendingRequests();

            assertThat(sentReqIds(), contains("a"));
            assertThat(sentCloseIds(), contains("a"));
            assertThat(sut.getSubscriptions().isEmpty(), is(true));
        }

        private void receiveWithin(Duration timeout, Response response) throws Exception {
            CompletableFuture.runAsync(() -> client.receive(response)).get(timeout.toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    /**
     * NIP-01: a new REQ with the same subscription id replaces the previous subscription.
     */
    @Nested
    class Replacement {

        @Test
        void itShouldEndReplacedSubscription() {
            start();

            TestSubscriber<Response> replaced = subscribe(sut.subscribe(req("a"), keepOpen()));
            TestSubscriber<Response> attached = subscribe(sut.attachTo(SubscriptionId.of("a")));
            TestSubscriber<Response> replacing = subscribe(sut.subscribe(reqWithLimit("a", 7), keepOpen()));

            assertThat(replaced.isTerminatedComplete(), is(true));
            assertThat(attached.isTerminatedComplete(), is(true));
            assertThat(replacing.isTerminated(), is(false));
            assertThat("the REQ replaces the subscription", sentCloseIds(), is(empty()));

            client.receive(event("a", note("a")));
            assertThat(replacing.getReceivedOnNext(), hasSize(1));
            assertThat(replaced.getReceivedOnNext(), is(empty()));
        }

        @Test
        void itShouldResubscribeOnlyTheReplacingSubscriptionAfterReconnect() {
            start();

            subscribe(sut.subscribe(req("a"), keepOpen()));
            subscribe(sut.subscribe(reqWithLimit("a", 7), keepOpen()));

            assertThat(sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)), is(true));
            sut.awaitPendingRequests();

            List<ReqRequest> reqs = client.sentRequests().stream().filter(Request::hasReq).map(Request::getReq).toList();
            assertThat(reqs, contains(req("a"), reqWithLimit("a", 7), reqWithLimit("a", 7)));
        }

        @Test
        void itShouldNotCloseReplacingSubscriptionWhenReplacedConsumerCancels() {
            start();

            TestSubscriber<Response> replaced = TestSubscriber.create();
            sut.subscribe(req("a"), keepOpen()).subscribe(replaced);
            TestSubscriber<Response> replacing = subscribe(sut.subscribe(reqWithLimit("a", 7), keepOpen()));

            replaced.cancel();

            assertThat(sentCloseIds(), is(empty()));
            assertThat(sut.getSubscriptions().keySet(), contains(SubscriptionId.of("a")));
            client.receive(event("a", note("a")));
            assertThat(replacing.getReceivedOnNext(), hasSize(1));
        }

        @Test
        void itShouldNotEndSubscriptionOpenedWhileAnotherWithTheSameIdEnds() throws Exception {
            start();
            ExecutorService executor = Executors.newFixedThreadPool(2);
            try {
                for (int i = 0; i < 2_000; i++) {
                    String id = "a" + i;
                    TestSubscriber<Response> ending = TestSubscriber.create();
                    sut.subscribe(req(id), keepOpen()).subscribe(ending);
                    TestSubscriber<Response> opened = TestSubscriber.create();

                    CyclicBarrier barrier = new CyclicBarrier(2);
                    Future<?> cancel = executor.submit(() -> {
                        awaitBarrier(barrier);
                        ending.cancel();
                    });
                    Future<?> subscribe = executor.submit(() -> {
                        awaitBarrier(barrier);
                        sut.subscribe(req(id), keepOpen()).subscribe(opened);
                    });
                    cancel.get(5, TimeUnit.SECONDS);
                    subscribe.get(5, TimeUnit.SECONDS);

                    assertThat("iteration " + i, opened.isTerminated(), is(false));
                    opened.cancel();
                    sut.awaitPendingRequests();

                    assertThat("iteration " + i + ": not left open", sut.getSubscriptions().keySet(),
                            not(hasItem(SubscriptionId.of(id))));
                    List<Request.KindCase> requests = client.sentRequests().stream()
                            .filter(it -> id.equals(it.hasReq() ? it.getReq().getId() : it.getClose().getId()))
                            .map(Request::getKindCase)
                            .toList();
                    assertThat("iteration " + i + ": closed on the relay", requests.getLast(), is(Request.KindCase.CLOSE));
                }
            } finally {
                executor.shutdownNow();
            }
        }

        @Test
        void itShouldNotEndSubscriptionOpenedWhileEoseOfReplacedOneIsHandled() {
            start();
            TestSubscriber<Response> replaced = subscribe(sut.subscribe(req("x")));
            TestSubscriber<Response> replacing = TestSubscriber.create();
            // opens the replacing subscription while the EOSE is delivered (synchronously, see class docs)
            sut.attach()
                    .filter(Response::hasEose)
                    .take(1)
                    .subscribe(it -> sut.subscribe(reqWithLimit("x", 7)).subscribe(replacing));


            client.receive(eose("x"));
            sut.awaitPendingRequests();

            assertThat(replaced.isTerminatedComplete(), is(true));
            assertThat(replacing.isTerminated(), is(false));
            assertThat(sut.getSubscriptions().keySet(), contains(SubscriptionId.of("x")));
            assertThat(sentCloseIds(), is(empty()));
        }

        @Test
        void itShouldCloseReplacingSubscriptionOnRelayWhenEndedByClosedOfReplacedOne() {

            start();
            subscribe(sut.subscribe(req("x"), keepOpen()));

            client.stallNextSend();
            sut.close(SubscriptionId.of("y")).subscribe(); // keeps the connection thread busy
            TestSubscriber<Response> replacing = TestSubscriber.create();
            sut.subscribe(reqWithLimit("x", 7), keepOpen()).subscribe(replacing); // its REQ is still queued
            // the relay closes the replaced subscription: cannot be told apart from closing the replacing one
            client.receive(closed("x", "error: for the replaced subscription"));
            client.resumeSends();
            sut.awaitPendingRequests();

            assertThat(replacing.isTerminatedComplete(), is(true));
            assertThat(sut.getSubscriptions().keySet(), not(hasItem(SubscriptionId.of("x"))));
            // the relay received the REQ of the replacing subscription afterwards: it is closed, not left open
            List<Request.KindCase> requests = client.sentRequests().stream()
                    .filter(it -> it.hasReq() ? it.getReq().getId().equals("x") : it.hasClose() && it.getClose().getId().equals("x"))
                    .map(Request::getKindCase)
                    .toList();
            assertThat(requests, contains(Request.KindCase.REQ, Request.KindCase.REQ, Request.KindCase.CLOSE));
        }

        @Test
        void itShouldReplaceSubscriptionWhenSubscribingToTheSameFluxAgain() {
            start();

            Flux<Response> subscription = sut.subscribe(req("a"), keepOpen());
            TestSubscriber<Response> first = subscribe(subscription);
            TestSubscriber<Response> second = subscribe(subscription);

            assertThat(first.isTerminatedComplete(), is(true));
            assertThat(second.isTerminated(), is(false));
            assertThat(sentReqIds(), contains("a", "a"));

            second.cancel();
            assertThat(sentCloseIds(), contains("a"));
            assertThat(sut.getSubscriptions().isEmpty(), is(true));
        }
    }

    /**
     * Code of the caller chained to the results of the client must not run on the connection thread: if it waited for
     * the client (e.g. another blocking call), the client would deadlock.
     */
    @Nested
    class CallerContinuations {

        private final List<String> threads = new CopyOnWriteArrayList<>();

        private void blockOnClient() {
            threads.add(Thread.currentThread().getName());
            sut.awaitPendingRequests(); // waits for the connection thread, like a blocking call of the client
        }

        /**
         * Keeps the connection thread busy with a reconnect till shortly after the call, so the result is emitted
         * asynchronously.
         */
        private void delayConnectionThread() throws InterruptedException {
            CountDownLatch connecting = client.stallNextConnect();
            sut.reconnect(Duration.ZERO).subscribe();
            assertThat(connecting.await(5, TimeUnit.SECONDS), is(true));
            CompletableFuture.runAsync(client::resumeConnect, CompletableFuture.delayedExecutor(300, TimeUnit.MILLISECONDS));
        }

        @Test
        void itShouldNotRunContinuationOfCloseOnConnectionThread() throws Exception {
            start(b -> b.deliveryScheduler(Schedulers.boundedElastic()));
            delayConnectionThread();

            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> sut.close(SubscriptionId.of("x"))
                    .doOnSuccess(it -> blockOnClient())
                    .block());
            assertThat(threads, everyItem(not(startsWith("nostr-connection"))));
        }

        @Test
        void itShouldNotRunContinuationOfReconnectOnConnectionThread() {
            start(b -> b.deliveryScheduler(Schedulers.boundedElastic()));

            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> sut.reconnect(Duration.ZERO)
                    .doOnNext(it -> blockOnClient())
                    .block());
            assertThat(threads, everyItem(not(startsWith("nostr-connection"))));
        }

        @Test
        void itShouldNotRunContinuationOfFailedSendOnConnectionThread() throws Exception {
            start(b -> b.deliveryScheduler(Schedulers.boundedElastic()));
            delayConnectionThread();
            client.failSends();

            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> sut.send(note("GM"))
                    .doOnError(e -> blockOnClient())
                    .onErrorComplete()
                    .block());
            assertThat(threads, hasSize(1));
            assertThat(threads, everyItem(not(startsWith("nostr-connection"))));
        }
    }

    @Nested
    class Overflow {

        @Test
        void itShouldEndOverflowingSubscriptionWithErrorAndCloseIt() {
            start();

            TestSubscriber<Response> slow = subscribeWithoutDemand(sut.subscribe(req("a"), keepOpen()));
            TestSubscriber<Response> other = subscribe(sut.subscribe(req("b"), keepOpen()));

            for (int i = 0; i < bufferSize; i++) {
                client.receive(event("a", note("a" + i)));
            }
            assertThat(sentCloseIds(), is(empty()));

            client.receive(event("a", note("overflow")));
            assertThat(sentCloseIds(), contains("a"));
            assertThat(sut.getSubscriptions().keySet(), contains(SubscriptionId.of("b")));

            slow.request(Long.MAX_VALUE);
            assertThat("buffered responses are delivered before the error", slow.getReceivedOnNext(), hasSize(bufferSize));
            Throwable error = slow.expectTerminalError();
            assertThat(error, isA(SlowConsumerException.class));
            assertThat(error.getMessage(), is("Consumer of subscription 'a' is too slow: more than 16 responses buffered."));

            client.receive(event("b", note("b")));
            assertThat(other.getReceivedOnNext(), hasSize(1));
            assertThat(other.isTerminated(), is(false));
        }

        @Test
        void itShouldEndOtherConsumersOfOverflowingSubscriptionWithError() {
            start();

            subscribeWithoutDemand(sut.subscribe(req("a"), keepOpen()));
            TestSubscriber<Response> attached = subscribe(sut.attachTo(SubscriptionId.of("a")));

            for (int i = 0; i < bufferSize + 1; i++) {
                client.receive(event("a", note("a" + i)));
            }

            assertThat(attached.getReceivedOnNext(), hasSize(bufferSize + 1));
            Throwable error = attached.expectTerminalError();
            assertThat(error, isA(SlowConsumerException.class));
            assertThat(error.getMessage(), is("Subscription 'a' has been closed: a consumer of it is too slow."));
        }

        @Test
        void itShouldNotCloseSubscriptionOnRelayThatHasBeenClosedByRelay() {
            start();

            TestSubscriber<Response> slow = subscribeWithoutDemand(sut.subscribe(req("a"), keepOpen()));
            for (int i = 0; i < bufferSize; i++) {
                client.receive(event("a", note("a" + i)));
            }

            client.receive(closed("a", "error: test"));

            slow.request(Long.MAX_VALUE);
            assertThat(slow.expectTerminalError(), isA(SlowConsumerException.class));
            assertThat("relays do not expect CLOSE after CLOSED", sentCloseIds(), is(empty()));
            assertThat(sut.getSubscriptions().isEmpty(), is(true));
        }

        @Test
        void itShouldNotCloseSubscriptionOnRelayThatThisClientDoesNotHaveOpen() {
            start();

            TestSubscriber<Response> slow = subscribeWithoutDemand(sut.attachTo(SubscriptionId.of("a")));
            for (int i = 0; i < bufferSize + 1; i++) {
                client.receive(event("a", note("a" + i)));
            }

            slow.request(Long.MAX_VALUE);
            assertThat(slow.expectTerminalError(), isA(SlowConsumerException.class));
            assertThat(sentCloseIds(), is(empty()));
        }

        @Test
        void itShouldEndOverflowingAttachedConsumerWithError() {
            start();

            TestSubscriber<Response> slow = subscribeWithoutDemand(sut.attach());
            TestSubscriber<Response> other = subscribe(sut.attach());
            TestSubscriber<Response> a = subscribe(sut.subscribe(req("a"), keepOpen()));

            for (int i = 0; i < bufferSize + 1; i++) {
                client.receive(notice("notice " + i));
            }
            client.receive(event("a", note("a")));

            slow.request(Long.MAX_VALUE);
            Throwable error = slow.expectTerminalError();
            assertThat(error, isA(SlowConsumerException.class));
            assertThat(error.getMessage(), startsWith("Consumer of all responses is too slow"));
            assertThat(sentCloseIds(), is(empty()));
            assertThat(other.getReceivedOnNext(), hasSize(bufferSize + 2));
            assertThat(other.isTerminated(), is(false));
            assertThat(a.getReceivedOnNext(), hasSize(1));
            assertThat(a.isTerminated(), is(false));
        }

        @Test
        void itShouldNotOverflowConsumersThatKeepUp() {
            start();

            TestSubscriber<Response> a = subscribe(sut.subscribe(req("a")));

            for (int i = 0; i < 10 * bufferSize; i++) {
                client.receive(event("a", note("a" + i)));
            }
            client.receive(eose("a"));

            assertThat(a.getReceivedOnNext(), hasSize(10 * bufferSize + 1));
            assertThat(a.isTerminatedComplete(), is(true));
        }

        @Test
        void itShouldEndOverflowingSubscriptionWhenClosingItFails() {
            start();

            TestSubscriber<Response> slow = subscribeWithoutDemand(sut.subscribe(req("a"), keepOpen()));
            TestSubscriber<Response> attached = subscribe(sut.attachTo(SubscriptionId.of("a")));
            client.failSends();

            assertDoesNotThrow(() -> {
                for (int i = 0; i < bufferSize + 1; i++) {
                    client.receive(event("a", note("a" + i)));
                }
            });

            assertThat(sut.getSubscriptions().isEmpty(), is(true));
            assertThat(attached.expectTerminalError(), isA(SlowConsumerException.class));
            slow.request(Long.MAX_VALUE);
            assertThat(slow.expectTerminalError(), isA(SlowConsumerException.class));
        }
    }

    @Nested
    class Lifecycle {

        @Test
        void itShouldReportConnectionState() throws Exception {
            sut = SimpleNostrClientService.builder(relayUri).webSocketClient(client).build();
            assertThat(sut.isConnected(), is(false));

            sut.startAsync().awaitRunning();
            assertThat(sut.isConnected(), is(true));

            sut.stopAsync().awaitTerminated(5, TimeUnit.SECONDS);
            assertThat(sut.isConnected(), is(false));
        }

        @Test
        void itShouldRejectRequestsBeforeStartWithoutStartingAThread() {
            sut = SimpleNostrClientService.builder(relayUri).webSocketClient(client).build();
            String threadPrefix = "nostr-connection-" + Integer.toHexString(System.identityHashCode(sut));

            for (Mono<?> request : List.of(sut.send(note("GM")), sut.auth(note("auth")), sut.close(SubscriptionId.of("a")))) {
                ExecutionException e = assertThrows(ExecutionException.class, () -> request.toFuture().get(5, TimeUnit.SECONDS));
                assertThat(e.getCause(), isA(IllegalStateException.class));
            }
            assertThat(sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)), is(false));

            // a thread would keep the JVM running: a client that has never been started is not shut down
            List<String> threads = Thread.getAllStackTraces().keySet().stream()
                    .map(Thread::getName)
                    .filter(it -> it.startsWith(threadPrefix))
                    .toList();
            assertThat(threads, is(empty()));
        }

        @Test
        void itShouldCloseNewConnectionWhenReconnectCannotResubscribe() {
            start();
            subscribe(sut.subscribe(req("a"), keepOpen()));
            client.failSends();

            TestSubscriber<Boolean> reconnect = TestSubscriber.create();
            sut.reconnect(Duration.ZERO).subscribe(reconnect);
            await().atMost(Duration.ofSeconds(5)).until(reconnect::isTerminated);

            assertThat(reconnect.isTerminatedError(), is(true));
            assertThat(client.connectionCount(), is(2));
            assertThat("the connection of the failed attempt is closed", client.isConnected(), is(false));
        }

        @Test
        void itShouldCloseConnectionOfReconnectCompletingAfterStopIsForced() throws Exception {
            start(b -> b.shutdownTimeout(Duration.ofMillis(300)));
            CountDownLatch connecting = client.stallNextConnectUninterruptibly();
            sut.reconnect(Duration.ZERO).subscribe(it -> {
            }, e -> {
            });
            assertThat(connecting.await(5, TimeUnit.SECONDS), is(true));

            sut.stopAsync().awaitTerminated(5, TimeUnit.SECONDS);
            client.resumeConnect();

            await().atMost(Duration.ofSeconds(5)).until(() -> client.connectionCount() == 2 && !client.isConnected());
        }

        // e.g. Tomcat waits for a blocked write before sending the close frame (up to 20 seconds)
        @Test
        void itShouldStopWithinShutdownTimeoutWhenClosingTheConnectionBlocks() {
            start(b -> b.shutdownTimeout(Duration.ofMillis(500)));
            client.stallSends();
            client.stallClosesWhileSendsStall();
            try {
                sut.send(note("blocks the connection thread")).subscribe(it -> {
                }, e -> {
                });
                await().atMost(Duration.ofSeconds(5)).until(() -> client.stalledSendCount() > 0);
                TestSubscriber<OkResponse> ok = TestSubscriber.create();
                sut.send(note("waits")).subscribe(ok);

                assertDoesNotThrow(() -> sut.stopAsync().awaitTerminated(3, TimeUnit.SECONDS));

                await().atMost(Duration.ofSeconds(1)).until(ok::isTerminated);
                assertThat(ok.expectTerminalError(), isA(ClientStoppedException.class));
            } finally {
                client.resumeSends();
            }
            await().atMost(Duration.ofSeconds(5)).until(() -> !client.isConnected());
        }

        @Test
        void itShouldCloseConnectionAndFailPendingRequestsWhenStopIsForced() throws Exception {
            start(b -> b.shutdownTimeout(Duration.ofMillis(500)));
            client.stallSends();
            try {
                sut.send(note("blocks the connection thread")).subscribe();
                TestSubscriber<Void> close = TestSubscriber.create();
                sut.close(SubscriptionId.of("a")).subscribe(close);

                sut.stopAsync().awaitTerminated(10, TimeUnit.SECONDS);

                await().atMost(Duration.ofSeconds(5)).until(close::isTerminated);
                assertThat(close.expectTerminalError(), isA(IllegalStateException.class));
                // closed in the background: closing might block, too
                await().atMost(Duration.ofSeconds(5)).until(() -> !client.isConnected());
            } finally {
                client.resumeSends();
            }
        }

        @Test
        void itShouldStopWhenReconnectingIsGivenUp() {
            start(b -> b
                    .onCloseHandler(new ReconnectOnClose(Duration.ofMillis(1), Duration.ofMillis(1), 2))
                    .connectTimeout(Duration.ofMillis(100)));
            client.neverConnect();

            client.disconnect(CloseStatus.GOING_AWAY);

            await().atMost(Duration.ofSeconds(5)).until(() -> sut.state() == Service.State.TERMINATED);
        }

        @Test
        void itShouldStopWhenGivingUp() {
            start();

            sut.giveUp(new IllegalStateException("Relay unreachable"));

            await().atMost(Duration.ofSeconds(5)).until(() -> sut.state() == Service.State.TERMINATED);
        }

        @Test
        void itShouldStopWithinShutdownTimeoutWhenConnectionThreadIsBlocked() throws Exception {
            Duration shutdownTimeout = Duration.ofSeconds(2);
            start(b -> b.shutdownTimeout(shutdownTimeout));
            client.stallSends();
            sut.send(note("blocks the connection thread")).subscribe();

            long startedAt = System.nanoTime();
            sut.stopAsync().awaitTerminated(10, TimeUnit.SECONDS);
            Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAt);

            assertThat(elapsed, lessThan(shutdownTimeout.plusMillis(500)));
        }

        @Test
        void itShouldStopWithinTenSecondsByDefault() {
            SimpleNostrClientService service = SimpleNostrClientService.builder(relayUri).webSocketClient(client).build();

            assertThat(service.getShutdownTimeout(), is(Duration.ofSeconds(10)));
        }

        @Test
        void itShouldSendReqAndRegisterSubscription() {



            start();

            ReqRequest req = req("a");
            subscribe(sut.subscribe(req));

            assertThat(client.sentRequests(), contains(Request.newBuilder().setReq(req).build()));
            assertThat(sut.getSubscriptions().keySet(), contains(SubscriptionId.of("a")));
        }

        @Test
        void itShouldCompleteAndCloseSubscriptionOnEndOfStream() {
            start();

            TestSubscriber<Response> a = subscribe(sut.subscribe(req("a")));

            client.receive(event("a", note("a")));
            client.receive(eose("a"));

            assertThat(a.isTerminatedComplete(), is(true));
            assertThat(a.getReceivedOnNext(), hasSize(2));
            assertThat(sentCloseIds(), contains("a"));
            assertThat(sut.getSubscriptions().isEmpty(), is(true));
        }

        @Test
        void itShouldCompleteSubscriptionOnEndOfStreamWhenClosingItFails() {
            start();

            TestSubscriber<Response> a = subscribe(sut.subscribe(req("a")));
            client.failSends();

            assertDoesNotThrow(() -> client.receive(eose("a")));

            assertThat(a.isTerminatedComplete(), is(true));
            assertThat(sut.getSubscriptions().isEmpty(), is(true));
        }

        @Test
        void itShouldKeepSubscriptionOpenOnEndOfStreamIfConfigured() {
            start();

            TestSubscriber<Response> a = subscribe(sut.subscribe(req("a"), keepOpen()));

            client.receive(eose("a"));
            client.receive(event("a", note("after eose")));

            assertThat(a.getReceivedOnNext(), hasSize(2));
            assertThat(a.isTerminated(), is(false));
            assertThat(sentCloseIds(), is(empty()));
            assertThat(sut.getSubscriptions().keySet(), contains(SubscriptionId.of("a")));
        }

        @Test
        void itShouldCompleteSubscriptionWhenClosedByRelay() {
            start();

            TestSubscriber<Response> a = subscribe(sut.subscribe(req("a"), keepOpen()));
            TestSubscriber<Response> attached = subscribe(sut.attachTo(SubscriptionId.of("a")));
            TestSubscriber<Response> b = subscribe(sut.subscribe(req("b"), keepOpen()));

            client.receive(closed("a", "error: test"));

            assertThat(a.isTerminatedComplete(), is(true));
            assertThat(a.getReceivedOnNext(), contains(closed("a", "error: test")));
            assertThat(attached.isTerminatedComplete(), is(true));
            assertThat("relays do not expect CLOSE after CLOSED", sentCloseIds(), is(empty()));
            assertThat(sut.getSubscriptions().keySet(), contains(SubscriptionId.of("b")));
            assertThat(b.isTerminated(), is(false));
        }

        @Test
        void itShouldCompleteSubscriptionWhenClosedByClient() {
            start();

            TestSubscriber<Response> a = subscribe(sut.subscribe(req("a"), keepOpen()));
            TestSubscriber<Response> attached = subscribe(sut.attachTo(SubscriptionId.of("a")));
            TestSubscriber<Response> b = subscribe(sut.subscribe(req("b"), keepOpen()));

            sut.close(SubscriptionId.of("a")).block(Duration.ofSeconds(5));

            assertThat(a.isTerminatedComplete(), is(true));
            assertThat(attached.isTerminatedComplete(), is(true));
            assertThat(sentCloseIds(), contains("a"));
            assertThat(sut.getSubscriptions().keySet(), contains(SubscriptionId.of("b")));
            assertThat(b.isTerminated(), is(false));
        }

        @Test
        void itShouldCompleteSubscriptionWhenClosingItFails() {
            start();

            TestSubscriber<Response> a = subscribe(sut.subscribe(req("a"), keepOpen()));
            client.failSends();

            RuntimeException e = assertThrows(RuntimeException.class, () -> sut.close(SubscriptionId.of("a")).block());

            assertThat(e.getCause(), isA(java.io.IOException.class));
            assertThat(a.isTerminatedComplete(), is(true));
            assertThat(sut.getSubscriptions().isEmpty(), is(true));
        }

        @Test
        void itShouldResubscribeAfterReconnect() {
            start(b -> b.onCloseHandler(reconnectImmediately));

            ReqRequest req = req("a");
            TestSubscriber<Response> a = subscribe(sut.subscribe(req, keepOpen()));

            client.disconnect(CloseStatus.GOING_AWAY);

            await().atMost(Duration.ofSeconds(5)).until(() -> sentReqIds().size() == 2);
            assertThat(client.connectionCount(), is(2));

            client.receive(event("a", note("after reconnect")));
            assertThat(a.getReceivedOnNext(), hasSize(1));
            assertThat(a.isTerminated(), is(false));
        }

        @Test
        void itShouldReconnectOnceWhenReconnectingManually() {
            start(b -> b.onCloseHandler(reconnectImmediately));

            assertThat(sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)), is(true));

            // closing the previous session must not be taken for a lost connection
            await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(1))
                    .until(client::connectionCount, is(2));
        }

        @Test
        void itShouldNotTakeConnectionDroppedWhileReconnectingForLostConnection() {
            List<CloseStatus> lost = new CopyOnWriteArrayList<>();
            start(b -> b.onCloseHandler((service, status) -> lost.add(status)));
            subscribe(sut.subscribe(req("a"), keepOpen()));

            client.dropConnectionsOnSend();

            // the attempt fails (and is retried by whoever reconnects): it must not start another reconnect
            assertThrows(RuntimeException.class, () -> sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)));
            assertThat(lost, is(empty()));
        }

        @Test
        void itShouldFailReconnectWhenConnectionIsDroppedRightAfterResubscribing() {
            List<CloseStatus> lost = new CopyOnWriteArrayList<>();
            start(b -> b.onCloseHandler((service, status) -> lost.add(status)));
            subscribe(sut.subscribe(req("a"), keepOpen()));

            client.dropConnectionsAfterSend();

            assertThrows(IllegalStateException.class, () -> sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)));
            assertThat(sentReqIds(), contains("a", "a"));
            assertThat(lost, is(empty()));
        }

        @Test
        void itShouldCallOnCloseHandlerWhenReconnectedConnectionIsLost() {
            List<CloseStatus> lost = new CopyOnWriteArrayList<>();
            start(b -> b.onCloseHandler((service, status) -> lost.add(status)));

            assertThat(sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)), is(true));
            assertThat(lost, is(empty()));

            client.disconnect(CloseStatus.GOING_AWAY);
            assertThat(lost, contains(CloseStatus.GOING_AWAY));
        }

        @Test
        void itShouldNotMultiplyReconnectsWhenRelayDropsEveryConnection() throws Exception {
            start(b -> b.onCloseHandler(new ReconnectOnClose(Duration.ofMillis(10), Duration.ofMillis(40))));
            subscribe(sut.subscribe(req("a"), keepOpen()));

            client.dropConnectionsOnSend();
            client.disconnect(CloseStatus.GOING_AWAY);

            Thread.sleep(1_000);
            int before = client.connectionCount();
            Thread.sleep(500);
            int connections = client.connectionCount() - before;

            // a single reconnect loop (40ms between attempts): about 12 connections per 500ms
            assertThat(connections, is(both(greaterThan(0)).and(lessThan(40))));
        }

        @Test
        void itShouldSendRequestOnceWhenSubscribingWhileReconnectIsPending() {
            start();
            subscribe(sut.subscribe(req("x"), keepOpen()));

            client.stallNextSend();
            sut.close(SubscriptionId.of("x")).subscribe(); // keeps the connection thread busy
            TestSubscriber<Boolean> reconnected = TestSubscriber.create();
            sut.reconnect(Duration.ZERO).subscribe(reconnected);
            sut.subscribe(req("a"), keepOpen()).subscribe();

            client.resumeSends();
            await().atMost(Duration.ofSeconds(5)).until(reconnected::isTerminated);
            sut.awaitPendingRequests();

            assertThat(reconnected.getReceivedOnNext(), contains(true));
            assertThat("sent once, on the new connection", sentReqIds(), contains("x", "a"));
        }

        @Test
        void itShouldNotResubscribeClosedSubscriptionsAfterReconnect() {
            start();

            subscribe(sut.subscribe(req("a")));
            subscribe(sut.subscribe(req("b"), keepOpen()));
            client.receive(eose("a"));

            assertThat(sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)), is(true));

            assertThat(sentReqIds(), contains("a", "b", "b"));
        }

        @Test
        void itShouldNotReconnectWhenNotRunning() throws Exception {
            sut = SimpleNostrClientService.builder(relayUri).webSocketClient(client).build();
            assertThat("not started", sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)), is(false));

            sut.startAsync().awaitRunning();
            sut.stopAsync().awaitTerminated(5, TimeUnit.SECONDS);
            assertThat("stopped", sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)), is(false));

            assertThat(client.connectionCount(), is(1));
        }

        @Test
        void itShouldNotWaitForPendingReconnectOnStop() {
            start();
            TestSubscriber<Boolean> reconnect = TestSubscriber.create();
            sut.reconnect(Duration.ofMinutes(1)).subscribe(reconnect);

            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> sut.stopAsync().awaitTerminated());
            assertThat(client.connectionCount(), is(1));

            await().atMost(Duration.ofSeconds(5)).until(reconnect::isTerminated);
            assertThat("not reconnected", reconnect.getReceivedOnNext(), contains(false));
        }

        @Test
        void itShouldNotLeaveConnectionOpenWhenStoppedWhileReconnecting() throws Exception {
            start();
            subscribe(sut.subscribe(req("a"), keepOpen()));

            CountDownLatch connecting = client.stallNextConnect();
            TestSubscriber<Boolean> reconnect = TestSubscriber.create();
            sut.reconnect(Duration.ZERO).subscribe(reconnect);
            assertThat(connecting.await(5, TimeUnit.SECONDS), is(true));

            sut.stopAsync();
            await().atMost(Duration.ofSeconds(5)).until(() -> sut.state() == Service.State.STOPPING);
            Thread.sleep(300); // lets stopping proceed while the connection is still being opened
            client.resumeConnect();
            sut.awaitTerminated(10, TimeUnit.SECONDS);

            assertThat("the connection opened while stopping is closed", client.isConnected(), is(false));
            assertThat(client.connectionCount(), is(2));
        }

        @Test
        void itShouldNotCallOnCloseHandlerAfterStop() throws Exception {
            List<CloseStatus> closeStatuses = new CopyOnWriteArrayList<>();
            start(b -> b.onCloseHandler((service, status) -> closeStatuses.add(status)));

            client.disconnect(CloseStatus.GOING_AWAY);
            assertThat(closeStatuses, contains(CloseStatus.GOING_AWAY));

            sut.stopAsync().awaitTerminated(5, TimeUnit.SECONDS);
            client.disconnect(CloseStatus.NORMAL);
            assertThat(closeStatuses, contains(CloseStatus.GOING_AWAY));
        }

        @Test
        void itShouldCloseSubscriptionsAndCompleteConsumersOnStop() throws Exception {
            start();

            TestSubscriber<Response> a = subscribe(sut.subscribe(req("a"), keepOpen()));
            TestSubscriber<Response> attached = subscribe(sut.attach());

            sut.stopAsync().awaitTerminated(5, TimeUnit.SECONDS);

            assertThat(a.isTerminatedComplete(), is(true));
            assertThat(attached.isTerminatedComplete(), is(true));
            assertThat(sentCloseIds(), contains("a"));
            assertThat(sut.getSubscriptions().isEmpty(), is(true));
        }

        @Test
        void itShouldCompleteConsumersSubscribingAfterStop() throws Exception {
            start();

            Flux<Response> attach = sut.attach();
            Flux<Response> attachTo = sut.attachTo(SubscriptionId.of("a"));
            Flux<Response> subscription = sut.subscribe(req("a"));
            sut.stopAsync().awaitTerminated(5, TimeUnit.SECONDS);

            assertThat(subscribe(attach).isTerminatedComplete(), is(true));
            assertThat(subscribe(attachTo).isTerminatedComplete(), is(true));
            assertThat(subscribe(subscription).isTerminated(), is(true));
        }

        @Test
        void itShouldRejectConsumersWhenNotConnected() throws Exception {
            sut = SimpleNostrClientService.builder(relayUri).webSocketClient(client).build();
            assertThrows(IllegalStateException.class, () -> sut.attach(), "not started");

            sut.startAsync().awaitRunning();
            sut.stopAsync().awaitTerminated(5, TimeUnit.SECONDS);

            assertThrows(IllegalStateException.class, () -> sut.subscribe(req("a")));
            assertThrows(IllegalStateException.class, () -> sut.attach());
            assertThrows(IllegalStateException.class, () -> sut.attachTo(SubscriptionId.of("a")));
        }

        @Test
        void itShouldStopWithinShutdownTimeoutWhileConnectingOnStart() {
            Duration shutdownTimeout = Duration.ofMillis(500);
            client.neverConnect();
            sut = SimpleNostrClientService.builder(relayUri)
                    .webSocketClient(client)
                    .onCloseHandler(noopOnCloseHandler)
                    .connectTimeout(Duration.ofSeconds(30))
                    .shutdownTimeout(shutdownTimeout)
                    .build();
            sut.startAsync();
            await().atMost(Duration.ofSeconds(5)).until(() -> client.connectAttempts() == 1);

            long startedAt = System.nanoTime();
            assertDoesNotThrow(() -> sut.stopAsync().awaitTerminated(5, TimeUnit.SECONDS));
            Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAt);

            assertThat(elapsed, lessThan(shutdownTimeout.plusMillis(500)));
        }

        @Test
        void itShouldCloseConnectionCompletingAfterStopWhileConnectingOnStart() throws Exception {
            client.neverConnect();
            sut = SimpleNostrClientService.builder(relayUri)
                    .webSocketClient(client)
                    .onCloseHandler(noopOnCloseHandler)
                    .connectTimeout(Duration.ofSeconds(30))
                    .build();
            sut.startAsync();
            await().atMost(Duration.ofSeconds(5)).until(() -> client.connectAttempts() == 1);
            sut.stopAsync().awaitTerminated(5, TimeUnit.SECONDS);

            client.completePendingConnect();

            await().atMost(Duration.ofSeconds(5)).until(() -> client.connectionCount() == 1 && !client.isConnected());
        }

        @Test
        void itShouldStopWithinShutdownTimeoutWhenHeartbeatIsBlocked() {
            Duration shutdownTimeout = Duration.ofMillis(500);
            start(b -> b.heartbeatInterval(Duration.ofMillis(10)).shutdownTimeout(shutdownTimeout));
            client.stallSends();
            // a ping is blocked on writing
            await().atMost(Duration.ofSeconds(5)).until(() -> client.stalledSendCount() > 0);

            long startedAt = System.nanoTime();
            assertDoesNotThrow(() -> sut.stopAsync().awaitTerminated(5, TimeUnit.SECONDS));
            Duration elapsed = Duration.ofNanos(System.nanoTime() - startedAt);

            assertThat(elapsed, lessThan(shutdownTimeout.plusMillis(500)));
        }

        @Test
        void itShouldCloseConnectionAsLostWhenNothingArrivesWithinHeartbeatTimeout() {
            List<CloseStatus> lost = new CopyOnWriteArrayList<>();
            start(b -> b.heartbeatInterval(Duration.ofMillis(50))
                    .heartbeatTimeout(Duration.ofMillis(200))
                    .onCloseHandler((service, status) -> lost.add(status)));
            client.ignorePings();

            await().atMost(Duration.ofSeconds(3)).until(() -> !client.isConnected());
            await().atMost(Duration.ofSeconds(3)).until(() -> lost.size() == 1);
        }

        @Test
        void itShouldKeepConnectionWhileRelayAnswersPings() {
            List<CloseStatus> lost = new CopyOnWriteArrayList<>();
            start(b -> b.heartbeatInterval(Duration.ofMillis(50))
                    .heartbeatTimeout(Duration.ofMillis(200))
                    .onCloseHandler((service, status) -> lost.add(status)));

            // well beyond the timeout
            await().atMost(Duration.ofSeconds(5)).until(() -> client.pingAttempts() > 15);

            assertThat(lost, is(empty()));
            assertThat(client.isConnected(), is(true));
        }

        @Test
        void itShouldKeepConnectionWhileMessagesArrive() throws Exception {
            start(b -> b.heartbeatInterval(Duration.ofMillis(50)).heartbeatTimeout(Duration.ofMillis(200)));
            client.ignorePings();

            for (int i = 0; i < 20; i++) {
                client.receive(notice("still alive"));
                Thread.sleep(50);
            }

            assertThat(client.isConnected(), is(true));
        }

        @Test
        void itShouldCloseConnectionWhenWritingIsBlockedBeyondHeartbeatTimeout() {
            start(b -> b.heartbeatInterval(Duration.ofMillis(50)).heartbeatTimeout(Duration.ofMillis(200)));
            // pings are not blocked
            client.stallNextSend();

            sut.send(note("blocks on writing")).subscribe(it -> {
            }, e -> {
            });
            await().atMost(Duration.ofSeconds(3)).until(() -> client.stalledSendCount() > 0);

            await().atMost(Duration.ofSeconds(3)).until(() -> !client.isConnected());
        }

        @Test
        void itShouldKeepConnectionWhenHeartbeatTimeoutIsDisabled() {
            List<CloseStatus> lost = new CopyOnWriteArrayList<>();
            start(b -> b.heartbeatInterval(Duration.ofMillis(50))
                    .heartbeatTimeout(Duration.ofMillis(200))
                    .disableHeartbeatTimeout()
                    .onCloseHandler((service, status) -> lost.add(status)));
            client.ignorePings();
            await().atMost(Duration.ofSeconds(5)).until(() -> client.pingAttempts() > 0);

            // well beyond the timeout set before disabling it
            await().during(Duration.ofMillis(600)).atMost(Duration.ofSeconds(2)).until(client::isConnected);
            assertThat(lost, is(empty()));
        }

        @Test
        void itShouldWaitTwentySecondsForMessagesAfterPingByDefault() {
            assertThat(SimpleNostrClientService.defaultHeartbeatTimeout, is(Duration.ofSeconds(20)));
        }

        @Test
        void itShouldKeepSendingHeartbeatsWhenSendingFails() {
            start(b -> b.heartbeatInterval(Duration.ofMillis(10)));
            client.failSends();

            int pingAttempts = client.pingAttempts();

            await().atMost(Duration.ofSeconds(5)).until(() -> client.pingAttempts() > pingAttempts + 1);
        }
    }

    /**
     * NIP-45: COUNT requests.
     */
    @Nested
    class Count {

        private final CountRequest request = CountRequest.newBuilder()
                .setId("q")
                .addFilters(Filter.newBuilder().setLimit(1).build())
                .build();

        @Test
        void itShouldSendCountRequestOnSubscription() {
            start();

            Mono<CountResult> count = sut.count(request);
            sut.awaitPendingRequests();
            assertThat("nothing is sent before subscription", client.sentRequests(), is(empty()));

            subscribe(count);
            sut.awaitPendingRequests();
            assertThat(client.sentRequests(), contains(Request.newBuilder().setCount(request).build()));
        }

        @Test
        void itShouldEmitCountOfRelay() {
            start();

            TestSubscriber<CountResult> count = subscribe(sut.count(request));
            client.receive(count("other", 1));
            client.receive(count("q", 42));

            assertThat(count.getReceivedOnNext(), contains(CountResult.newBuilder().setCount(42).build()));
            assertThat(count.isTerminatedComplete(), is(true));
        }

        @Test
        void itShouldEndWithReasonOfRelayWhenCountIsRefused() {
            start();

            TestSubscriber<CountResult> count = subscribe(sut.count(request));
            client.receive(closed("q", "unsupported: COUNT is not supported"));

            SubscriptionClosedException error = (SubscriptionClosedException) count.expectTerminalError();
            assertThat(error.getSubscriptionId(), is(SubscriptionId.of("q")));
            assertThat(error.getPrefix(), is("unsupported"));
            assertThat("the relay does not expect a CLOSE", sentCloseIds(), is(empty()));
        }

        @Test
        void itShouldEndWithErrorOnlyTheCountWhenRequestCannotBeSent() {
            start();

            TestSubscriber<Response> attached = subscribe(sut.attachTo(SubscriptionId.of("q")));
            client.failSends();
            TestSubscriber<CountResult> count = subscribe(sut.count(request));

            assertThat(count.expectTerminalError().getCause(), isA(IOException.class));
            assertThat(attached.isTerminated(), is(false));
        }

        @Test
        void itShouldFailWhenClientStopsBeforeRelayResponds() {
            start();

            TestSubscriber<CountResult> count = subscribe(sut.count(request));
            sut.stopAsync().awaitTerminated();

            await().atMost(Duration.ofSeconds(5)).until(count::isTerminated);
            assertThat(count.expectTerminalError(), isA(ClientStoppedException.class));
        }
    }

    @Nested
    class Send {

        @Test
        void itShouldSendEventOnSubscription() {
            start();

            Event event = note("GM");
            sut.send(event).subscribe().dispose();
            sut.awaitPendingRequests();

            assertThat(client.sentRequests(), contains(Request.newBuilder()
                    .setEvent(EventRequest.newBuilder().setEvent(event))
                    .build()));
        }

        @Test
        void itShouldSendAuthOnSubscription() {
            start();

            Event event = note("auth");
            sut.auth(event).subscribe().dispose();
            sut.awaitPendingRequests();

            assertThat(client.sentRequests(), contains(Request.newBuilder()
                    .setAuth(AuthRequest.newBuilder().setEvent(event))
                    .build()));
        }

        @Test
        void itShouldNotSendWithoutSubscription() {
            start();

            sut.send(note("GM"));
            sut.auth(note("auth"));

            assertThat(client.sentRequests(), is(empty()));
        }

        @Test
        void itShouldEmitOkOfRelayOnSend() {
            start();

            Event event = note("GM");
            TestSubscriber<OkResponse> ok = subscribe(sut.send(event));

            client.receive(ok(note("other"), true, ""));
            assertThat(ok.isTerminated(), is(false));

            client.receive(ok(event, false, "blocked: test"));
            assertThat(ok.getReceivedOnNext(), contains(ok(event, false, "blocked: test").getOk()));
            assertThat(ok.isTerminatedComplete(), is(true));
        }

        @Test
        void itShouldEmitOkOfRelayOnAuth() {
            start();

            Event event = note("auth");
            TestSubscriber<OkResponse> ok = subscribe(sut.auth(event));

            client.receive(ok(event, true, ""));

            assertThat(ok.getReceivedOnNext(), contains(ok(event, true, "").getOk()));
        }

        @Test
        void itShouldEmitOkToEverySenderOfTheSameEvent() {
            start();

            Event event = note("GM");
            TestSubscriber<OkResponse> ok0 = subscribe(sut.send(event));
            TestSubscriber<OkResponse> ok1 = subscribe(sut.send(event));

            client.receive(ok(event, true, ""));

            assertThat(ok0.getReceivedOnNext(), contains(ok(event, true, "").getOk()));
            assertThat(ok1.getReceivedOnNext(), contains(ok(event, true, "").getOk()));
        }

        @Test
        void itShouldEmitOkOnlyOnce() {
            start();

            Event event = note("GM");
            TestSubscriber<OkResponse> ok = subscribe(sut.send(event));

            client.receive(ok(event, true, ""));
            client.receive(ok(event, true, "duplicate: test"));

            assertThat(ok.getReceivedOnNext(), contains(ok(event, true, "").getOk()));
        }

        @Test
        void itShouldDeliverOkToAttachedConsumersButNotToSubscribers() {
            start();

            TestSubscriber<Response> attached = subscribe(sut.attach());
            TestSubscriber<Response> a = subscribe(sut.subscribe(req("a"), keepOpen()));

            Event event = note("GM");
            subscribe(sut.send(event));
            client.receive(ok(event, true, ""));

            assertThat(attached.getReceivedOnNext(), contains(ok(event, true, "")));
            assertThat(a.getReceivedOnNext(), is(empty()));
        }

        @Test
        void itShouldFailPendingSendsOnStop() throws Exception {
            start();

            TestSubscriber<OkResponse> ok = subscribe(sut.send(note("GM")));

            sut.stopAsync().awaitTerminated(5, TimeUnit.SECONDS);

            await().atMost(Duration.ofSeconds(5)).until(ok::isTerminated);
            assertThat(ok.expectTerminalError(), isA(ClientStoppedException.class));
        }

        @Test
        void itShouldFailPendingSendsWithCauseWhenGivingUp() {
            start();

            TestSubscriber<OkResponse> ok = subscribe(sut.send(note("GM")));

            sut.giveUp(new IOException("Relay unreachable"));

            await().atMost(Duration.ofSeconds(5)).until(ok::isTerminated);
            Throwable error = ok.expectTerminalError();
            assertThat(error, isA(ClientStoppedException.class));
            assertThat(error.getCause().getMessage(), is("Relay unreachable"));
        }

        @Test
        void itShouldFailWithClientStoppedWhenSentAfterStop() throws Exception {
            start();
            sut.stopAsync().awaitTerminated(5, TimeUnit.SECONDS);

            CompletableFuture<OkResponse> ok = sut.send(note("GM")).toFuture();

            ExecutionException e = assertThrows(ExecutionException.class, () -> ok.get(5, TimeUnit.SECONDS));
            assertThat(e.getCause(), isA(ClientStoppedException.class));
        }

        @Test
        void itShouldFailWithCauseWhenSentAfterGivingUp() {
            start();
            sut.giveUp(new IOException("Relay unreachable"));
            await().atMost(Duration.ofSeconds(5)).until(() -> sut.state() == Service.State.TERMINATED);

            Throwable error = assertThrows(ClientStoppedException.class, () -> sut.send(note("GM")).block(Duration.ofSeconds(5)));
            assertThat(error.getCause().getMessage(), is("Relay unreachable"));
        }

        // a usage error: a client that has never been started is never stopped
        @Test
        void itShouldFailWithIllegalStateWhenNeverStarted() {
            sut = SimpleNostrClientService.builder(relayUri).webSocketClient(client).build();

            IllegalStateException e = assertThrows(IllegalStateException.class, () -> sut.send(note("GM")).block(Duration.ofSeconds(5)));
            assertThat(e, not(isA(ClientStoppedException.class)));
        }

        @Test
        void itShouldFailWithCauseWhenSentAfterStartingFailed() {
            client.failNextConnects(1);
            // not stopped after the test: it has failed
            SimpleNostrClientService service = SimpleNostrClientService.builder(relayUri)
                    .webSocketClient(client)
                    .onCloseHandler(noopOnCloseHandler)
                    .build();
            assertThrows(IllegalStateException.class, () -> service.startAsync().awaitRunning(5, TimeUnit.SECONDS));

            Throwable error = assertThrows(ClientStoppedException.class, () -> service.send(note("GM")).block(Duration.ofSeconds(5)));
            assertThat(error.getCause(), is(service.failureCause()));
        }

        @Test
        void itShouldFailWhenSendingFails() {
            start();
            client.failSends();

            TestSubscriber<OkResponse> ok = subscribe(sut.send(note("GM")));

            assertThat(ok.expectTerminalError().getCause(), isA(java.io.IOException.class));
        }
    }

    /**
     * NIP-42: requests refused with {@code auth-required:} are sent once more after authenticating.
     */
    @Nested
    class Authentication {

        private final Signer signer = SimpleSigner.random();

        private static final String authRequired = "auth-required: we only accept events from registered users";

        private Event sentAuthEvent(int index) {
            awaitPendingRequests();
            return client.sentRequests().stream()
                    .filter(Request::hasAuth)
                    .map(it -> it.getAuth().getEvent())
                    .toList()
                    .get(index);
        }

        private long sentAuthCount() {
            awaitPendingRequests();
            return client.sentRequests().stream().filter(Request::hasAuth).count();
        }

        @Test
        void itShouldAuthenticateAndResendEventRefusedWithAuthRequired() {
            start(b -> b.authenticator(Authenticator.of(signer)));
            client.receive(auth("challenge-1"));
            Event event = note("GM");
            TestSubscriber<OkResponse> ok = subscribe(sut.send(event));

            client.receive(ok(event, false, authRequired));
            Event authEvent = sentAuthEvent(0);
            assertThat(Nip42.getChallenge(authEvent), is(Optional.of("challenge-1")));
            assertThat(Nip42.getRelay(authEvent), is(Optional.of(relayUri)));
            assertThat(authEvent.getPubkey(), is(ByteString.fromHex(signer.getPublicKey().value.toHex())));

            client.receive(ok(authEvent, true, ""));
            assertThat(sentEvents(), contains(event, event));

            client.receive(ok(event, true, ""));
            assertThat(ok.getReceivedOnNext(), hasSize(1));
            assertThat(ok.getReceivedOnNext().getFirst().getSuccess(), is(true));
        }

        @Test
        void itShouldPassRefusalOnWithoutAuthenticator() {
            start();
            client.receive(auth("challenge-1"));
            Event event = note("GM");
            TestSubscriber<OkResponse> ok = subscribe(sut.send(event));

            client.receive(ok(event, false, authRequired));

            assertThat(ok.getReceivedOnNext().getFirst().getMessage(), is(authRequired));
            assertThat(sentAuthCount(), is(0L));
        }

        @Test
        void itShouldPassRefusalOnWhenAuthenticatorDeclines() {
            start(b -> b.authenticator((challenge, relay) -> Mono.empty()));
            client.receive(auth("challenge-1"));
            Event event = note("GM");
            TestSubscriber<OkResponse> ok = subscribe(sut.send(event));

            client.receive(ok(event, false, authRequired));

            assertThat(ok.getReceivedOnNext().getFirst().getMessage(), is(authRequired));
            assertThat(sentAuthCount(), is(0L));
        }

        @Test
        void itShouldPassRefusalOnWhenAuthIsRefused() {
            start(b -> b.authenticator(Authenticator.of(signer)));
            client.receive(auth("challenge-1"));
            Event event = note("GM");
            TestSubscriber<OkResponse> ok = subscribe(sut.send(event));

            client.receive(ok(event, false, authRequired));
            client.receive(ok(sentAuthEvent(0), false, "restricted: not on the allowlist"));

            assertThat(ok.getReceivedOnNext().getFirst().getMessage(), is(authRequired));
            assertThat(sentEvents(), contains(event));
        }

        @Test
        void itShouldSendRefusedEventOnlyOnceMore() {
            start(b -> b.authenticator(Authenticator.of(signer)));
            client.receive(auth("challenge-1"));
            Event event = note("GM");
            TestSubscriber<OkResponse> ok = subscribe(sut.send(event));

            client.receive(ok(event, false, authRequired));
            client.receive(ok(sentAuthEvent(0), true, ""));
            awaitPendingRequests();
            client.receive(ok(event, false, authRequired));

            assertThat(ok.getReceivedOnNext().getFirst().getMessage(), is(authRequired));
            assertThat(sentEvents(), contains(event, event));
            assertThat(sentAuthCount(), is(1L));
        }

        @Test
        void itShouldAuthenticateOncePerChallengeForConcurrentRefusals() {
            start(b -> b.authenticator(Authenticator.of(signer)));
            client.receive(auth("challenge-1"));
            Event first = note("first");
            Event second = note("second");
            subscribe(sut.send(first));
            subscribe(sut.send(second));

            client.receive(ok(first, false, authRequired));
            // relays send the outstanding challenge again with a refusal
            client.receive(auth("challenge-1"));
            client.receive(ok(second, false, authRequired));
            client.receive(ok(sentAuthEvent(0), true, ""));

            assertThat(sentAuthCount(), is(1L));
            assertThat(sentEvents(), containsInAnyOrder(first, second, first, second));
        }

        private final CountRequest countRequest = CountRequest.newBuilder()
                .setId("q")
                .addFilters(Filter.newBuilder().setLimit(1).build())
                .build();

        private long sentCountRequests() {
            awaitPendingRequests();
            return client.sentRequests().stream().filter(Request::hasCount).count();
        }

        @Test
        void itShouldAuthenticateAndResendCountRefusedWithAuthRequired() {
            start(b -> b.authenticator(Authenticator.of(signer)));
            client.receive(auth("challenge-1"));
            TestSubscriber<CountResult> count = subscribe(sut.count(countRequest));

            client.receive(closed("q", authRequired));
            client.receive(ok(sentAuthEvent(0), true, ""));
            assertThat(sentCountRequests(), is(2L));

            client.receive(count("q", 42));
            assertThat(count.getReceivedOnNext(), hasSize(1));
        }

        @Test
        void itShouldPassCountRefusalOnWithoutAuthenticator() {
            start();
            client.receive(auth("challenge-1"));
            TestSubscriber<CountResult> count = subscribe(sut.count(countRequest));

            client.receive(closed("q", authRequired));

            assertThat(count.expectTerminalError(), isA(SubscriptionClosedException.class));
            assertThat(sentCountRequests(), is(1L));
        }

        @Test
        void itShouldSendRefusedCountOnlyOnceMore() {
            start(b -> b.authenticator(Authenticator.of(signer)));
            client.receive(auth("challenge-1"));
            TestSubscriber<CountResult> count = subscribe(sut.count(countRequest));

            client.receive(closed("q", authRequired));
            client.receive(ok(sentAuthEvent(0), true, ""));
            awaitPendingRequests();
            client.receive(closed("q", authRequired));

            assertThat(((SubscriptionClosedException) count.expectTerminalError()).getPrefix(), is("auth-required"));
            assertThat(sentCountRequests(), is(2L));
        }

        @Test
        void itShouldAuthenticateAndResubscribeWhenRelayRequiresAuth() {
            start(b -> b.authenticator(Authenticator.of(signer)));
            client.receive(auth("challenge-1"));
            TestSubscriber<Response> subscription = subscribe(sut.subscribe(req("a"), keepOpen()));

            client.receive(closed("a", authRequired));
            assertThat(subscription.isTerminated(), is(false));
            client.receive(ok(sentAuthEvent(0), true, ""));
            assertThat(sentReqIds(), contains("a", "a"));

            Event event = note("GM");
            client.receive(event("a", event));
            assertThat(subscription.getReceivedOnNext(), contains(event("a", event)));
        }

        @Test
        void itShouldEndSubscriptionRefusedWithAuthRequiredWithoutAuthenticator() {
            start();
            client.receive(auth("challenge-1"));
            TestSubscriber<Response> subscription = subscribe(sut.subscribe(req("a"), keepOpen()));

            client.receive(closed("a", authRequired));

            assertThat(subscription.isTerminatedComplete(), is(true));
            assertThat(subscription.getReceivedOnNext(), contains(closed("a", authRequired)));
            assertThat(sentReqIds(), contains("a"));
        }

        @Test
        void itShouldEndSubscriptionWhenAuthIsRefused() {
            start(b -> b.authenticator(Authenticator.of(signer)));
            client.receive(auth("challenge-1"));
            TestSubscriber<Response> subscription = subscribe(sut.subscribe(req("a"), keepOpen()));

            client.receive(closed("a", authRequired));
            client.receive(ok(sentAuthEvent(0), false, "restricted: not on the allowlist"));

            await().atMost(Duration.ofSeconds(5)).until(subscription::isTerminated);
            assertThat(subscription.getReceivedOnNext(), contains(closed("a", authRequired)));
            assertThat(sentReqIds(), contains("a"));
            assertThat(sut.getSubscriptions().keySet(), is(empty()));
        }

        @Test
        void itShouldResubscribeOnlyOnceMorePerConnection() {
            start(b -> b.authenticator(Authenticator.of(signer)));
            client.receive(auth("challenge-1"));
            TestSubscriber<Response> subscription = subscribe(sut.subscribe(req("a"), keepOpen()));

            client.receive(closed("a", authRequired));
            client.receive(ok(sentAuthEvent(0), true, ""));
            awaitPendingRequests();
            client.receive(closed("a", authRequired));

            assertThat(subscription.isTerminatedComplete(), is(true));
            assertThat(sentReqIds(), contains("a", "a"));
            assertThat(sentAuthCount(), is(1L));
        }

        // NIP-42: relays may send the challenge only after the refusal (e.g. the relays of this project do)
        @Test
        void itShouldWaitForChallengeSentAfterRefusalOfEvent() {
            start(b -> b.authenticator(Authenticator.of(signer)));
            Event event = note("GM");
            TestSubscriber<OkResponse> ok = subscribe(sut.send(event));

            client.receive(ok(event, false, authRequired));
            assertThat(ok.isTerminated(), is(false));
            client.receive(auth("challenge-1"));
            Event authEvent = sentAuthEvent(0);
            assertThat(Nip42.getChallenge(authEvent), is(Optional.of("challenge-1")));

            client.receive(ok(authEvent, true, ""));
            assertThat(sentEvents(), contains(event, event));
            client.receive(ok(event, true, ""));
            assertThat(ok.getReceivedOnNext().getFirst().getSuccess(), is(true));
        }

        @Test
        void itShouldWaitForChallengeSentAfterRefusalOfCount() {
            start(b -> b.authenticator(Authenticator.of(signer)));
            TestSubscriber<CountResult> count = subscribe(sut.count(countRequest));

            client.receive(closed("q", authRequired));
            client.receive(auth("challenge-1"));
            client.receive(ok(sentAuthEvent(0), true, ""));
            assertThat(sentCountRequests(), is(2L));

            client.receive(count("q", 42));
            assertThat(count.getReceivedOnNext(), hasSize(1));
        }

        @Test
        void itShouldWaitForChallengeSentAfterRefusalOfSubscription() {
            start(b -> b.authenticator(Authenticator.of(signer)));
            TestSubscriber<Response> subscription = subscribe(sut.subscribe(req("a"), keepOpen()));

            client.receive(closed("a", authRequired));
            client.receive(auth("challenge-1"));
            assertThat(subscription.isTerminated(), is(false));
            client.receive(ok(sentAuthEvent(0), true, ""));
            assertThat(sentReqIds(), contains("a", "a"));

            Event event = note("GM");
            client.receive(event("a", event));
            assertThat(subscription.getReceivedOnNext(), contains(event("a", event)));
        }

        @Test
        void itShouldPassRefusalsOnWhenNoChallengeArrives() {
            start(b -> b.authenticator(Authenticator.of(signer)).authChallengeTimeout(Duration.ofMillis(200)));
            Event event = note("GM");
            TestSubscriber<OkResponse> ok = subscribe(sut.send(event));
            TestSubscriber<CountResult> count = subscribe(sut.count(countRequest));
            TestSubscriber<Response> subscription = subscribe(sut.subscribe(req("a"), keepOpen()));

            client.receive(ok(event, false, authRequired));
            client.receive(closed("q", authRequired));
            client.receive(closed("a", authRequired));

            await().atMost(Duration.ofSeconds(5)).until(() -> ok.isTerminated() && count.isTerminated() && subscription.isTerminated());
            assertThat(ok.getReceivedOnNext().getFirst().getMessage(), is(authRequired));
            assertThat(((SubscriptionClosedException) count.expectTerminalError()).getPrefix(), is("auth-required"));
            assertThat(subscription.getReceivedOnNext(), contains(closed("a", authRequired)));
            assertThat(sentAuthCount(), is(0L));
            assertThat(sentEvents(), contains(event));
        }

        // a challenge belongs to its connection: none can arrive for a lost one
        @Test
        void itShouldStopWaitingForChallengeWhenConnectionIsLost() {
            start(b -> b.onCloseHandler(noopOnCloseHandler).authenticator(Authenticator.of(signer)));
            Event event = note("GM");
            TestSubscriber<OkResponse> ok = subscribe(sut.send(event));
            TestSubscriber<CountResult> count = subscribe(sut.count(countRequest));
            client.receive(ok(event, false, authRequired));
            client.receive(closed("q", authRequired));

            client.disconnect(CloseStatus.GOING_AWAY);

            // well before the timeout for the challenge
            await().atMost(Duration.ofSeconds(2)).until(() -> ok.isTerminated() && count.isTerminated());
            assertThat(ok.getReceivedOnNext().getFirst().getMessage(), is(authRequired));
            assertThat(count.expectTerminalError(), isA(SubscriptionClosedException.class));
            assertThat(sentAuthCount(), is(0L));
        }

        @Test
        void itShouldStopWaitingForChallengeWhenClientStops() throws Exception {
            start(b -> b.authenticator(Authenticator.of(signer)));
            Event event = note("GM");
            TestSubscriber<OkResponse> ok = subscribe(sut.send(event));
            client.receive(ok(event, false, authRequired));

            sut.stopAsync().awaitTerminated(5, TimeUnit.SECONDS);

            await().atMost(Duration.ofSeconds(2)).until(ok::isTerminated);
            assertThat(ok.expectTerminalError(), isA(ClientStoppedException.class));
        }

        // spam: a relay must not make the client authenticate (or sign) more than once per request and challenge

        @Test
        void itShouldIgnoreUnsolicitedRefusalsAndChallenges() {
            start(b -> b.authenticator(Authenticator.of(signer)));
            for (int i = 0; i < 100; i++) {
                client.receive(auth("challenge-" + i));
                client.receive(closed("unknown-" + i, authRequired));
                client.receive(ok(note("not sent " + i), false, authRequired));
            }
            awaitPendingRequests();

            assertThat(sentAuthCount(), is(0L));
            assertThat(client.sentRequests(), is(empty()));
        }

        @Test
        void itShouldAuthenticateOnceForManyRequestsRefusedBeforeTheChallenge() {
            AtomicInteger signed = new AtomicInteger();
            start(b -> b.authenticator((challenge, relay) -> {
                signed.incrementAndGet();
                return Authenticator.of(signer).authenticate(challenge, relay);
            }));
            List<Event> events = IntStream.range(0, 10).mapToObj(i -> note("GM " + i)).toList();
            events.forEach(event -> subscribe(sut.send(event)));

            events.forEach(event -> client.receive(ok(event, false, authRequired)));
            // relays send the outstanding challenge again, e.g. with every refusal
            for (int i = 0; i < 10; i++) {
                client.receive(auth("challenge-1"));
            }
            client.receive(ok(sentAuthEvent(0), true, ""));

            assertThat(signed.get(), is(1));
            assertThat(sentAuthCount(), is(1L));
            assertThat(sentEvents(), hasSize(20));
        }

        @Test
        void itShouldNotLoopWhenRelayKeepsRefusingWithNewChallenges() {
            start(b -> b.authenticator(Authenticator.of(signer)));
            Event event = note("GM");
            TestSubscriber<OkResponse> ok = subscribe(sut.send(event));
            TestSubscriber<Response> subscription = subscribe(sut.subscribe(req("a"), keepOpen()));

            client.receive(ok(event, false, authRequired));
            client.receive(closed("a", authRequired));
            client.receive(auth("challenge-1"));
            client.receive(ok(sentAuthEvent(0), true, ""));
            awaitPendingRequests();
            for (int i = 2; i < 50; i++) {
                client.receive(ok(event, false, authRequired));
                client.receive(closed("a", authRequired));
                client.receive(auth("challenge-" + i));
            }

            assertThat(ok.getReceivedOnNext().getFirst().getMessage(), is(authRequired));
            assertThat(subscription.isTerminatedComplete(), is(true));
            assertThat(sentEvents(), contains(event, event));
            assertThat(sentReqIds(), contains("a", "a"));
            assertThat(sentAuthCount(), is(1L));
        }

        @Test
        void itShouldAuthenticateAgainAfterReconnectWhenRelayRequiresAuth() {
            start(b -> b.onCloseHandler(noopOnCloseHandler).authenticator(Authenticator.of(signer)));
            client.receive(auth("challenge-1"));
            TestSubscriber<Response> subscription = subscribe(sut.subscribe(req("a"), keepOpen()));
            client.receive(closed("a", authRequired));
            client.receive(ok(sentAuthEvent(0), true, ""));
            assertThat(sentReqIds(), contains("a", "a"));

            client.disconnect(CloseStatus.GOING_AWAY);
            assertThat(sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)), is(true));
            client.receive(auth("challenge-2"));
            client.receive(closed("a", authRequired));
            Event authEvent = sentAuthEvent(1);
            assertThat(Nip42.getChallenge(authEvent), is(Optional.of("challenge-2")));
            client.receive(ok(authEvent, true, ""));

            assertThat(sentReqIds(), contains("a", "a", "a", "a"));
            assertThat(subscription.isTerminated(), is(false));
        }

        @Test
        void itShouldAnswerChallengeOfTheCurrentConnection() {
            start(b -> b.onCloseHandler(noopOnCloseHandler).authenticator(Authenticator.of(signer)));
            client.receive(auth("challenge-1"));
            client.disconnect(CloseStatus.GOING_AWAY);
            assertThat(sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)), is(true));
            client.receive(auth("challenge-2"));
            Event event = note("GM");
            subscribe(sut.send(event));

            client.receive(ok(event, false, authRequired));

            assertThat(Nip42.getChallenge(sentAuthEvent(0)), is(Optional.of("challenge-2")));
        }

        // the challenge of the lost connection is not answered: the client waits for one of the current connection
        @Test
        void itShouldPassRefusalOnWithoutChallengeOfTheCurrentConnection() {
            start(b -> b.onCloseHandler(noopOnCloseHandler).authenticator(Authenticator.of(signer))
                    .authChallengeTimeout(Duration.ofMillis(200)));
            client.receive(auth("challenge-1"));
            client.disconnect(CloseStatus.GOING_AWAY);
            assertThat(sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)), is(true));
            Event event = note("GM");
            TestSubscriber<OkResponse> ok = subscribe(sut.send(event));

            client.receive(ok(event, false, authRequired));

            await().atMost(Duration.ofSeconds(5)).until(ok::isTerminated);
            assertThat(ok.getReceivedOnNext().getFirst().getMessage(), is(authRequired));
            assertThat(sentAuthCount(), is(0L));
        }

        // signs only after signing has been released
        private Authenticator signingAfter(Sinks.Empty<Void> signing) {
            return (challenge, relay) -> signing.asMono().then(Authenticator.of(signer).authenticate(challenge, relay));
        }

        @Test
        void itShouldNotSendAuthOnAnotherConnectionThanTheOneOfItsChallenge() {
            Sinks.Empty<Void> signing = Sinks.empty();
            start(b -> b.onCloseHandler(noopOnCloseHandler).authenticator(signingAfter(signing)));
            client.receive(auth("challenge-1"));
            Event event = note("GM");
            TestSubscriber<OkResponse> ok = subscribe(sut.send(event));
            client.receive(ok(event, false, authRequired));

            client.disconnect(CloseStatus.GOING_AWAY);
            assertThat(sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)), is(true));
            signing.tryEmitEmpty();

            await().atMost(Duration.ofSeconds(5)).until(ok::isTerminated);
            assertThat(ok.getReceivedOnNext().getFirst().getMessage(), is(authRequired));
            assertThat(sentAuthCount(), is(0L));
        }

        @Test
        void itShouldKeepSubscriptionSentAgainOnNewConnectionWhenAuthenticatingOnLostConnectionFails() {
            Sinks.Empty<Void> signing = Sinks.empty();
            start(b -> b.onCloseHandler(noopOnCloseHandler).authenticator(signingAfter(signing)));
            client.receive(auth("challenge-1"));
            TestSubscriber<Response> subscription = subscribe(sut.subscribe(req("a"), keepOpen()));
            client.receive(closed("a", authRequired));

            client.disconnect(CloseStatus.GOING_AWAY);
            assertThat(sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)), is(true));
            signing.tryEmitEmpty();

            await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(2)).until(() -> !subscription.isTerminated());
            assertThat(sentReqIds(), contains("a", "a"));
            assertThat(sentAuthCount(), is(0L));
            assertThat(sut.getSubscriptions().keySet(), contains(SubscriptionId.of("a")));
        }

        @Test
        void itShouldAuthenticateReplacingSubscriptionOnNewConnection() {
            start(b -> b.onCloseHandler(noopOnCloseHandler).authenticator(Authenticator.of(signer)));
            subscribe(sut.subscribe(req("a"), keepOpen()));
            TestSubscriber<Response> replacing = subscribe(sut.subscribe(req("a"), keepOpen()));
            awaitPendingRequests();

            client.disconnect(CloseStatus.GOING_AWAY);
            assertThat(sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)), is(true));
            client.receive(auth("challenge-2"));
            client.receive(closed("a", authRequired));
            client.receive(ok(sentAuthEvent(0), true, ""));

            assertThat(sentReqIds(), contains("a", "a", "a", "a"));
            assertThat(replacing.isTerminated(), is(false));
        }

        @Test
        void itShouldFailSendWhenClientStopsWhileAuthenticating() throws Exception {
            start(b -> b.authenticator((challenge, relay) -> Mono.never()));
            client.receive(auth("challenge-1"));
            Event event = note("GM");
            TestSubscriber<OkResponse> ok = subscribe(sut.send(event));
            client.receive(ok(event, false, authRequired));

            sut.stopAsync().awaitTerminated(5, TimeUnit.SECONDS);

            await().atMost(Duration.ofSeconds(5)).until(ok::isTerminated);
            assertThat(ok.expectTerminalError(), isA(ClientStoppedException.class));
        }

        @Test
        void itShouldFailCountWhenClientStopsWhileAuthenticating() throws Exception {
            start(b -> b.authenticator((challenge, relay) -> Mono.never()));
            client.receive(auth("challenge-1"));
            TestSubscriber<CountResult> count = subscribe(sut.count(countRequest));
            client.receive(closed("q", authRequired));

            sut.stopAsync().awaitTerminated(5, TimeUnit.SECONDS);

            await().atMost(Duration.ofSeconds(5)).until(count::isTerminated);
            assertThat(count.expectTerminalError(), isA(ClientStoppedException.class));
        }

        @Test
        void itShouldEndSubscriptionWhenSendingItsReqAgainAfterAuthenticatingFails() {
            start(b -> b.authenticator(Authenticator.of(signer)));
            client.receive(auth("challenge-1"));
            TestSubscriber<Response> subscription = subscribe(sut.subscribe(req("a"), keepOpen()));
            client.receive(closed("a", authRequired));
            Event authEvent = sentAuthEvent(0);

            client.failSends();
            client.receive(ok(authEvent, true, ""));

            await().atMost(Duration.ofSeconds(5)).until(subscription::isTerminated);
            assertThat(subscription.isTerminatedError(), is(true));
            assertThat(sut.getSubscriptions().keySet(), is(empty()));
        }

        @Test
        void itShouldPassHeldBackRefusalOnlyToTheSubscriptionItBelongsTo() {
            start(b -> b.authenticator(Authenticator.of(signer)));
            client.receive(auth("challenge-1"));
            subscribe(sut.subscribe(req("a"), keepOpen()));
            client.receive(closed("a", authRequired));
            Event authEvent = sentAuthEvent(0);
            TestSubscriber<Response> replacing = subscribe(sut.subscribe(req("a"), keepOpen()));
            awaitPendingRequests();

            client.receive(ok(authEvent, false, "restricted: not on the allowlist"));

            await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(2)).until(() -> !replacing.isTerminated());
            assertThat(replacing.getReceivedOnNext(), is(empty()));
        }

        @Test
        void itShouldPassHeldBackRefusalOnToConsumersOfAllResponsesRightAwayAndOnce() {
            start(b -> b.authenticator(Authenticator.of(signer)));
            client.receive(auth("challenge-1"));
            TestSubscriber<Response> all = subscribe(sut.attach());
            TestSubscriber<Response> subscription = subscribe(sut.subscribe(req("a"), keepOpen()));

            client.receive(closed("a", authRequired));
            await().atMost(Duration.ofSeconds(5)).until(() -> all.getReceivedOnNext().contains(closed("a", authRequired)));
            assertThat(subscription.getReceivedOnNext(), is(empty()));

            client.receive(ok(sentAuthEvent(0), false, "restricted: not on the allowlist"));
            await().atMost(Duration.ofSeconds(5)).until(subscription::isTerminated);
            assertThat(subscription.getReceivedOnNext(), contains(closed("a", authRequired)));
            await().atMost(Duration.ofSeconds(5)).until(() -> all.getReceivedOnNext().stream().anyMatch(Response::hasOk));
            assertThat(all.getReceivedOnNext().stream().filter(Response::hasClosed).count(), is(1L));
        }

        @Test
        void itShouldKeepSubscriptionWhenConnectionIsLostWhileAwaitingOkOfAuth() {
            start(b -> b.onCloseHandler(noopOnCloseHandler).authenticator(Authenticator.of(signer)));
            client.receive(auth("challenge-1"));
            TestSubscriber<Response> subscription = subscribe(sut.subscribe(req("a"), keepOpen()));
            client.receive(closed("a", authRequired));
            assertThat(sentAuthCount(), is(1L));

            // fails the AUTH: no reconnect yet
            client.disconnect(CloseStatus.GOING_AWAY);

            await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(2)).until(() -> !subscription.isTerminated());
            assertThat(sut.getSubscriptions().keySet(), contains(SubscriptionId.of("a")));
            assertThat(sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)), is(true));
            assertThat(sentReqIds(), contains("a", "a"));
        }

        @Test
        void itShouldNotPassHeldBackRefusalOnToConsumersAttachedToReplacingSubscription() {
            start(b -> b.authenticator(Authenticator.of(signer)));
            client.receive(auth("challenge-1"));
            subscribe(sut.subscribe(req("a"), keepOpen()));
            client.receive(closed("a", authRequired));
            Event authEvent = sentAuthEvent(0);
            subscribe(sut.subscribe(req("a"), keepOpen()));
            TestSubscriber<Response> attached = subscribe(sut.attachTo(SubscriptionId.of("a")));

            client.receive(ok(authEvent, false, "restricted: not on the allowlist"));

            await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(2)).until(() -> !attached.isTerminated());
            assertThat(attached.getReceivedOnNext(), is(empty()));
        }

        @Test
        void itShouldPassRefusalOnToCountWithTheIdOfASubscription() {
            start(b -> b.authenticator(Authenticator.of(signer)));
            client.receive(auth("challenge-1"));
            subscribe(sut.subscribe(req("q"), keepOpen()));
            TestSubscriber<CountResult> count = subscribe(sut.count(countRequest));

            // the relay may refuse either request with the same id
            client.receive(closed("q", authRequired));
            client.receive(ok(sentAuthEvent(0), false, "restricted: not on the allowlist"));

            await().atMost(Duration.ofSeconds(5)).until(count::isTerminated);
            assertThat(count.expectTerminalError(), isA(SubscriptionClosedException.class));
        }

        @Test
        void itShouldFailOnTheDeliverySchedulerWhenClientStopsWhileAuthenticating() throws Exception {
            reactor.core.scheduler.Scheduler scheduler = Schedulers.newSingle("delivery-test");
            try {
                CompletableFuture<Void> signing = new CompletableFuture<>();
                start(b -> b.deliveryScheduler(scheduler).authenticator((challenge, relay) -> {
                    signing.complete(null);
                    return Mono.never();
                }));
                client.receive(auth("challenge-1"));
                Event event = note("GM");
                CompletableFuture<String> thread = new CompletableFuture<>();
                sut.send(event).subscribe(it -> {
                }, e -> thread.complete(Thread.currentThread().getName()));
                awaitPendingRequests();
                client.receive(ok(event, false, authRequired));
                signing.get(5, TimeUnit.SECONDS);

                sut.stopAsync().awaitTerminated(5, TimeUnit.SECONDS);

                assertThat(thread.get(5, TimeUnit.SECONDS), startsWith("delivery-test"));
            } finally {
                scheduler.dispose();
            }
        }
    }

    /**
     * While the connection is lost, requests wait for the reconnect.
     */
    @Nested
    class LostConnection {

        private void loseConnection() {
            start();
            client.disconnect(CloseStatus.GOING_AWAY);
        }

        private void reconnect() {
            assertThat(sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)), is(true));
            awaitPendingRequests();
        }

        @Test
        void itShouldSendEventIssuedWhileConnectionIsLostAfterReconnect() {
            loseConnection();
            Event event = note("GM");

            TestSubscriber<OkResponse> ok = subscribe(sut.send(event));
            assertThat(ok.isTerminated(), is(false));
            assertThat(client.sentRequests(), is(empty()));

            reconnect();
            assertThat(client.sentRequests(), contains(Request.newBuilder()
                    .setEvent(EventRequest.newBuilder().setEvent(event).build())
                    .build()));

            client.receive(ok(event, true, ""));
            assertThat(ok.getReceivedOnNext(), hasSize(1));
        }

        @Test
        void itShouldSendRequestsIssuedWhileConnectionIsLostInOrder() {
            loseConnection();
            Event first = note("first");
            Event second = note("second");

            subscribe(sut.send(first));
            subscribe(sut.send(second));
            reconnect();

            assertThat(client.sentRequests().stream().map(it -> it.getEvent().getEvent()).toList(),
                    contains(first, second));
        }

        @Test
        void itShouldSendCountIssuedWhileConnectionIsLostAfterReconnect() {
            loseConnection();
            CountRequest request = CountRequest.newBuilder()
                    .setId("q")
                    .addFilters(Filter.newBuilder().setLimit(1).build())
                    .build();

            TestSubscriber<CountResult> count = subscribe(sut.count(request));
            reconnect();
            client.receive(count("q", 42));

            assertThat(count.getReceivedOnNext(), hasSize(1));
        }

        @Test
        void itShouldSendReqOfSubscriptionOpenedWhileConnectionIsLostOnceAfterReconnect() {
            loseConnection();

            subscribe(sut.subscribe(req("a"), keepOpen()));
            reconnect();

            assertThat(sentReqIds(), contains("a"));
        }

        @Test
        void itShouldResendUnansweredEventAfterReconnect() {
            start();
            Event event = note("GM");
            TestSubscriber<OkResponse> ok = subscribe(sut.send(event));

            client.disconnect(CloseStatus.GOING_AWAY);
            reconnect();
            assertThat(sentEvents(), contains(event, event));

            client.receive(ok(event, true, "duplicate: already have this event"));
            assertThat(ok.getReceivedOnNext(), hasSize(1));
        }

        @Test
        void itShouldNotResendAnsweredEvent() {
            start();
            Event event = note("GM");
            subscribe(sut.send(event));
            client.receive(ok(event, true, ""));

            client.disconnect(CloseStatus.GOING_AWAY);
            reconnect();

            assertThat(sentEvents(), contains(event));
        }

        @Test
        void itShouldNotResendEventWhoseConsumerCancelled() {
            start();
            Event event = note("GM");
            subscribe(sut.send(event)).cancel();

            client.disconnect(CloseStatus.GOING_AWAY);
            reconnect();

            assertThat(sentEvents(), contains(event));
        }

        @Test
        void itShouldResendUnansweredEventsBeforeRequestsIssuedWhileConnectionIsLost() {
            start();
            Event first = note("first");
            subscribe(sut.send(first));
            client.disconnect(CloseStatus.GOING_AWAY);
            Event second = note("second");
            subscribe(sut.send(second));

            reconnect();

            assertThat(sentEvents(), contains(first, first, second));
        }

        @Test
        void itShouldResendUnansweredCountAfterReconnect() {
            start();
            CountRequest request = CountRequest.newBuilder()
                    .setId("q")
                    .addFilters(Filter.newBuilder().setLimit(1).build())
                    .build();
            TestSubscriber<CountResult> count = subscribe(sut.count(request));

            client.disconnect(CloseStatus.GOING_AWAY);
            reconnect();
            assertThat(client.sentRequests().stream().filter(Request::hasCount).count(), is(2L));

            client.receive(count("q", 42));
            assertThat(count.getReceivedOnNext(), hasSize(1));
        }

        @Test
        void itShouldFailUnansweredAuthWhenConnectionIsLost() {
            start();
            Event event = note("auth");
            TestSubscriber<OkResponse> ok = subscribe(sut.auth(event));

            client.disconnect(CloseStatus.GOING_AWAY);

            await().atMost(Duration.ofSeconds(5)).until(ok::isTerminated);
            assertThat(ok.expectTerminalError(), isA(ConnectionLostException.class));

            reconnect();
            assertThat(client.sentRequests().stream().filter(Request::hasAuth).count(), is(1L));
        }

        // an AUTH answers the challenge of its connection: it is never sent on another one
        @Test
        void itShouldFailAuthIssuedWhileConnectionIsLost() {
            loseConnection();

            TestSubscriber<OkResponse> ok = subscribe(sut.auth(note("auth")));
            // right away, not only once reconnected
            assertThat(ok.isTerminated(), is(true));
            reconnect();

            await().atMost(Duration.ofSeconds(5)).until(ok::isTerminated);
            assertThat(ok.expectTerminalError(), isA(ConnectionLostException.class));
            assertThat(client.sentRequests().stream().filter(Request::hasAuth).count(), is(0L));
        }

        @Test
        void itShouldFailAuthQueuedWhenConnectionIsLostBeforeItIsSent() {
            start();
            // keeps the connection thread busy, so that the AUTH stays queued
            client.stallNextSend();
            sut.send(note("blocks on writing")).subscribe(it -> {
            }, e -> {
            });
            await().atMost(Duration.ofSeconds(5)).until(() -> client.stalledSendCount() > 0);

            TestSubscriber<OkResponse> ok = TestSubscriber.create();
            sut.auth(note("auth")).subscribe(ok);
            client.disconnect(CloseStatus.GOING_AWAY);
            client.resumeSends();
            reconnect();

            await().atMost(Duration.ofSeconds(5)).until(ok::isTerminated);
            assertThat(ok.expectTerminalError(), isA(ConnectionLostException.class));
            assertThat(client.sentRequests().stream().filter(Request::hasAuth).count(), is(0L));
        }

        // like go-nostr: the loss does not wait for a blocked write (Tomcat waits up to 20 seconds)
        @Test
        void itShouldFailAuthWhenConnectionIsLostWhileItsWriteIsBlocked() {
            start();
            client.stallNextSend();
            TestSubscriber<OkResponse> ok = TestSubscriber.create();
            sut.auth(note("auth")).subscribe(ok);
            await().atMost(Duration.ofSeconds(5)).until(() -> client.stalledSendCount() > 0);
            try {
                client.disconnect(CloseStatus.GOING_AWAY);

                await().atMost(Duration.ofSeconds(2)).until(ok::isTerminated);
                assertThat(ok.expectTerminalError(), isA(ConnectionLostException.class));
            } finally {
                client.resumeSends();
            }
        }

        // the relay may close the connection before the write of the AUTH returns
        @Test
        void itShouldFailAuthWhenConnectionIsLostWhileSendingIt() {
            start();
            client.dropConnectionsAfterSend();

            TestSubscriber<OkResponse> ok = subscribe(sut.auth(note("auth")));

            await().atMost(Duration.ofSeconds(5)).until(ok::isTerminated);
            assertThat(ok.expectTerminalError(), isA(ConnectionLostException.class));
        }

        @Test
        void itShouldFailUnansweredAuthWhenReconnectFails() {
            start();
            TestSubscriber<OkResponse> ok = subscribe(sut.auth(note("auth")));

            client.failNextConnects(1);
            assertThrows(RuntimeException.class, () -> sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5)));

            await().atMost(Duration.ofSeconds(5)).until(ok::isTerminated);
            assertThat(ok.expectTerminalError(), isA(ConnectionLostException.class));
        }

        @Test
        void itShouldAttachWhileConnectionIsLost() {
            loseConnection();

            assertDoesNotThrow(() -> sut.attach());
            assertDoesNotThrow(() -> sut.attachTo(SubscriptionId.of("a")));
        }

        @Test
        void itShouldCloseSubscriptionWhileConnectionIsLostWithoutSendingClose() {
            start();
            subscribe(sut.subscribe(req("a"), keepOpen()));
            client.disconnect(CloseStatus.GOING_AWAY);

            TestSubscriber<Void> close = subscribe(sut.close(SubscriptionId.of("a")));
            reconnect();

            assertThat(close.isTerminatedComplete(), is(true));
            assertThat(sentReqIds(), contains("a"));
            assertThat(sentCloseIds(), is(empty()));
        }

        @Test
        void itShouldNotSendRequestsIssuedWhileConnectionIsLostWhoseConsumerCancelled() {
            loseConnection();
            TestSubscriber<OkResponse> ok = subscribe(sut.send(note("GM")));
            TestSubscriber<CountResult> count = subscribe(sut.count(CountRequest.newBuilder()
                    .setId("q")
                    .addFilters(Filter.newBuilder().setLimit(1).build())
                    .build()));
            awaitPendingRequests();

            // e.g. timed out
            ok.cancel();
            count.cancel();
            reconnect();

            assertThat(client.sentRequests(), is(empty()));
        }

        @Test
        void itShouldFailRequestWithClientStoppedWhenStoppingWhileConnectionIsLost() throws Exception {
            start(b -> b.onCloseHandler(noopOnCloseHandler));
            // keeps the connection thread busy
            client.stallNextSend();
            sut.send(note("blocks on writing")).subscribe(it -> {
            }, e -> {
            });
            await().atMost(Duration.ofSeconds(5)).until(() -> client.stalledSendCount() > 0);
            client.disconnect(CloseStatus.GOING_AWAY);
            // not waiting for the connection thread: it is blocked
            TestSubscriber<OkResponse> ok = TestSubscriber.create();
            sut.send(note("GM")).subscribe(ok);

            sut.stopAsync();
            client.resumeSends();
            sut.awaitTerminated(5, TimeUnit.SECONDS);

            await().atMost(Duration.ofSeconds(5)).until(ok::isTerminated);
            assertThat(ok.expectTerminalError(), isA(ClientStoppedException.class));
        }

        @Test
        void itShouldNotHoldRequestWhoseConsumerIsGoneBeforeTheConnectionThreadTakesIt() {
            start(b -> b.onCloseHandler(noopOnCloseHandler));
            // keeps the connection thread busy
            client.stallNextSend();
            sut.send(note("blocks on writing")).subscribe(it -> {
            }, e -> {
            });
            await().atMost(Duration.ofSeconds(5)).until(() -> client.stalledSendCount() > 0);
            client.disconnect(CloseStatus.GOING_AWAY);

            // e.g. timed out while waiting for the connection thread
            sut.send(note("GM")).subscribe().dispose();
            client.resumeSends();
            awaitPendingRequests();

            assertThat(sut.heldRequestCount(), is(0));
        }

        @Test
        void itShouldReleaseRequestsIssuedWhileConnectionIsLostWhenStoppingTimesOut() throws Exception {
            start(b -> b.onCloseHandler(noopOnCloseHandler).shutdownTimeout(Duration.ofMillis(300)));
            subscribe(sut.subscribe(req("a"), keepOpen()));
            client.disconnect(CloseStatus.GOING_AWAY);
            subscribe(sut.send(note("GM")));
            assertThat(sut.heldRequestCount(), is(1));

            // the reconnect blocks on sending the REQ again: stopping cannot clean up on the connection thread
            client.stallSends();
            sut.reconnect(Duration.ZERO).subscribe(it -> {
            }, e -> {
            });
            await().atMost(Duration.ofSeconds(5)).until(() -> client.stalledSendCount() > 0);
            sut.stopAsync().awaitTerminated(5, TimeUnit.SECONDS);

            assertThat(sut.heldRequestCount(), is(0));
            client.resumeSends();
        }
    }

    @Nested
    class Configuration {

        // the constructor creating a StandardWebSocketClient requires a JSR-356 runtime, see integration tests
        @Test
        void itShouldReconnectOnCloseWithOwnHandlerPerClientByDefault() {
            // the handler keeps the backoff of its client: it must not be shared
            OnCloseHandler first = SimpleNostrClientService.builder(relayUri).webSocketClient(client).build().getOnCloseHandler();
            OnCloseHandler second = SimpleNostrClientService.builder(relayUri).webSocketClient(client).build().getOnCloseHandler();

            assertThat(first, isA(ReconnectOnClose.class));
            assertThat(second, isA(ReconnectOnClose.class));
            assertThat(first, not(sameInstance(second)));
        }

        @Test
        void itShouldNotShareDefaultHandlerBetweenClientsOfTheSameBuilder() {
            SimpleNostrClientService.Builder builder = SimpleNostrClientService.builder(relayUri).webSocketClient(client);

            assertThat(builder.build().getOnCloseHandler(), not(sameInstance(builder.build().getOnCloseHandler())));
        }


        @Test
        void itShouldCreateServiceWithConstructors() {
            assertThat(new SimpleNostrClientService(relayUri, client).getRelayUri(), is(relayUri));
            assertThat(new SimpleNostrClientService(relayUri, client, Duration.ofSeconds(1)).getRelayUri(), is(relayUri));
            assertThat(new SimpleNostrClientService(relayUri, client, Duration.ofSeconds(1), noopOnCloseHandler).getRelayUri(), is(relayUri));
        }

        @Test
        void itShouldRejectInvalidOptions() {
            SimpleNostrClientService.Builder builder = SimpleNostrClientService.builder(relayUri);

            assertThrows(NullPointerException.class, () -> SimpleNostrClientService.builder(null));
            assertThrows(IllegalArgumentException.class, () -> builder.bufferSize(0));
            assertThrows(IllegalArgumentException.class, () -> builder.heartbeatInterval(Duration.ZERO));
            assertThrows(NullPointerException.class, () -> builder.webSocketClient(null));
            assertThrows(NullPointerException.class, () -> builder.onCloseHandler(null));
            assertThrows(NullPointerException.class, () -> builder.deliveryScheduler(null));
            assertThrows(NullPointerException.class, () -> builder.handshakeHeaders(null));
            assertThrows(IllegalArgumentException.class, () -> builder.connectTimeout(Duration.ZERO));
            assertThrows(IllegalArgumentException.class, () -> builder.shutdownTimeout(Duration.ZERO));
            assertThrows(IllegalArgumentException.class, () -> builder.heartbeatTimeout(Duration.ZERO));
            assertThrows(IllegalArgumentException.class, () -> builder.connectAttempts(0, Duration.ZERO, Duration.ZERO));
            assertThrows(IllegalArgumentException.class, () -> builder.connectAttempts(2, Duration.ZERO, Duration.ofSeconds(1)));

            // not representable in nanoseconds (about 292 years)
            Duration tooLong = Duration.ofNanos(Long.MAX_VALUE).plusNanos(1);
            assertThrows(IllegalArgumentException.class, () -> builder.heartbeatInterval(tooLong));
            assertThrows(IllegalArgumentException.class, () -> builder.connectTimeout(tooLong));
            assertThrows(IllegalArgumentException.class, () -> builder.shutdownTimeout(tooLong));
            assertThrows(IllegalArgumentException.class, () -> builder.heartbeatTimeout(tooLong));
            assertThrows(IllegalArgumentException.class, () -> builder.connectAttempts(2, Duration.ofSeconds(1), tooLong));
            assertThrows(IllegalArgumentException.class, () -> builder.connectAttempts(2, Duration.ofSeconds(2), Duration.ofSeconds(1)));
        }

        @Test
        void itShouldSendHandshakeHeadersOnEveryConnect() {
            WebSocketHttpHeaders headers = new WebSocketHttpHeaders();
            headers.set(HttpHeaders.USER_AGENT, "test-agent");
            start(b -> b.handshakeHeaders(headers));
            headers.set(HttpHeaders.USER_AGENT, "changed after build");

            assertThat(client.handshakeHeaders().getFirst(HttpHeaders.USER_AGENT), is("test-agent"));

            sut.reconnect(Duration.ZERO).block(Duration.ofSeconds(5));
            assertThat(client.connectionCount(), is(2));
            assertThat(client.handshakeHeaders().getFirst(HttpHeaders.USER_AGENT), is("test-agent"));
        }

        @Test
        void itShouldRetryConnectingOnStart() {
            client.failNextConnects(2);

            start(b -> b.connectAttempts(3, Duration.ofMillis(10), Duration.ofMillis(10)));

            assertThat(client.connectAttempts(), is(3));
            assertThat(sut.isConnected(), is(true));
        }

        @Test
        void itShouldBackOffExponentiallyBetweenConnectAttempts() {
            client.failNextConnects(3);

            start(b -> b.connectAttempts(4, Duration.ofMillis(100), Duration.ofMillis(400)));

            // with jitter, each delay is at least half of the backoff: 100, 200, 400 ms
            List<Duration> gaps = client.connectAttemptGaps();
            assertThat(gaps, hasSize(3));
            assertThat(gaps.get(0), greaterThanOrEqualTo(Duration.ofMillis(50)));
            assertThat(gaps.get(1), greaterThanOrEqualTo(Duration.ofMillis(100)));
            assertThat(gaps.get(2), greaterThanOrEqualTo(Duration.ofMillis(200)));
        }

        @Test
        void itShouldFailToStartWithLastErrorAfterMaxConnectAttempts() {
            client.failNextConnects(3);
            SimpleNostrClientService service = SimpleNostrClientService.builder(relayUri)
                    .webSocketClient(client)
                    .onCloseHandler(noopOnCloseHandler)
                    .connectAttempts(2, Duration.ofMillis(10), Duration.ofMillis(10))
                    .build();

            service.startAsync();

            assertThrows(IllegalStateException.class, () -> service.awaitRunning(5, TimeUnit.SECONDS));
            assertThat(client.connectAttempts(), is(2));
            assertThat(service.failureCause().getCause().getMessage(), is("Connection refused"));
        }

        @Test
        void itShouldStopWhileWaitingToRetryConnecting() {
            client.failNextConnects(Integer.MAX_VALUE);
            sut = SimpleNostrClientService.builder(relayUri)
                    .webSocketClient(client)
                    .onCloseHandler(noopOnCloseHandler)
                    .connectAttempts(3, Duration.ofSeconds(30), Duration.ofSeconds(30))
                    .build();
            sut.startAsync();
            await().atMost(Duration.ofSeconds(5)).until(() -> client.connectAttempts() == 1);

            assertDoesNotThrow(() -> sut.stopAsync().awaitTerminated(2, TimeUnit.SECONDS));
            assertThat(client.connectAttempts(), is(1));
        }

        @Test
        void itShouldNotRetryConnectingOnStartByDefault() {
            client.failNextConnects(1);
            SimpleNostrClientService service = SimpleNostrClientService.builder(relayUri)
                    .webSocketClient(client)
                    .onCloseHandler(noopOnCloseHandler)
                    .build();

            service.startAsync();

            assertThrows(IllegalStateException.class, () -> service.awaitRunning(5, TimeUnit.SECONDS));
            assertThat(client.connectAttempts(), is(1));
        }

        @Test
        void itShouldFailToStartWhenConnectTimesOut() {
            client.neverConnect();
            SimpleNostrClientService service = SimpleNostrClientService.builder(relayUri)
                    .webSocketClient(client)
                    .onCloseHandler(noopOnCloseHandler)
                    .connectTimeout(Duration.ofMillis(200))
                    .build();

            service.startAsync();

            assertThrows(IllegalStateException.class, () -> service.awaitRunning(5, TimeUnit.SECONDS));
            assertThat(service.failureCause(), isA(java.util.concurrent.TimeoutException.class));
        }

        @Test
        void itShouldCloseConnectionOpenedAfterConnectTimedOut() {
            client.neverConnect();
            SimpleNostrClientService service = SimpleNostrClientService.builder(relayUri)
                    .webSocketClient(client)
                    .onCloseHandler(noopOnCloseHandler)
                    .connectTimeout(Duration.ofMillis(200))
                    .build();
            service.startAsync();
            assertThrows(IllegalStateException.class, () -> service.awaitRunning(5, TimeUnit.SECONDS));

            client.completePendingConnect();

            await().atMost(Duration.ofSeconds(5)).until(() -> !client.isConnected());
        }

        @Test
        void itShouldLimitSendTimeByDefault() {
            start();

            assertThat(((ConcurrentWebSocketSessionDecorator) sut.getSession()).getSendTimeLimit(), is(60_000));
        }

        @Test
        void itShouldDeliverResponsesOnTheDeliveryScheduler() {
            reactor.core.scheduler.Scheduler scheduler = Schedulers.newSingle("delivery-test");
            try {
                start(b -> b.deliveryScheduler(scheduler));

                CompletableFuture<String> thread = new CompletableFuture<>();
                sut.attach().subscribe(it -> thread.complete(Thread.currentThread().getName()));
                client.receive(notice("hello"));

                assertThat(thread.join(), startsWith("delivery-test"));
            } finally {
                scheduler.dispose();
            }
        }
    }

    // ---------------------------------------------------------------------------------------- helpers

    private void start() {
        start(UnaryOperator.identity());
    }

    private void start(UnaryOperator<SimpleNostrClientService.Builder> customizer) {
        sut = customizer.apply(SimpleNostrClientService.builder(relayUri)
                        .webSocketClient(client)
                        .heartbeatInterval(Duration.ofMinutes(1))
                        .onCloseHandler(noopOnCloseHandler)
                        .bufferSize(bufferSize)
                        .deliveryScheduler(Schedulers.immediate()))
                .build();
        sut.startAsync().awaitRunning();
    }

    /**
     * Subscribes and waits till requests issued on subscription (e.g. a REQ) have been sent, like a relay can only
     * respond after it has received them.
     */
    private <T> TestSubscriber<T> subscribe(org.reactivestreams.Publisher<T> publisher) {
        TestSubscriber<T> subscriber = TestSubscriber.create();
        publisher.subscribe(subscriber);
        awaitPendingRequests();
        return subscriber;
    }

    /**
     * A consumer that does not request any responses, i.e. one that is infinitely slow without blocking a thread.
     */
    private <T> TestSubscriber<T> subscribeWithoutDemand(org.reactivestreams.Publisher<T> publisher) {
        TestSubscriber<T> subscriber = TestSubscriber.<T>builder().initialRequest(0).build();
        publisher.subscribe(subscriber);
        awaitPendingRequests();
        return subscriber;
    }

    private void awaitPendingRequests() {
        if (sut.isRunning()) {
            sut.awaitPendingRequests();
        }
    }

    private void blockUntilReleased() {
        try {
            releaseBlockedConsumers.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static String describe(Request request) {
        return switch (request.getKindCase()) {
            case REQ -> "REQ " + request.getReq().getId();
            case CLOSE -> "CLOSE " + request.getClose().getId();
            default -> request.getKindCase().name();
        };
    }

    private static void awaitBarrier(CyclicBarrier barrier) {
        try {
            barrier.await(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static ReqRequest reqWithLimit(String id, int limit) {
        return ReqRequest.newBuilder()
                .setId(id)
                .addFilters(Filter.newBuilder().setLimit(limit).build())
                .build();
    }

    private List<Event> sentEvents() {
        awaitPendingRequests();
        return client.sentRequests().stream()
                .filter(Request::hasEvent)
                .map(it -> it.getEvent().getEvent())
                .toList();
    }

    private List<String> sentCloseIds() {
        awaitPendingRequests();
        return client.sentRequests().stream()
                .filter(Request::hasClose)
                .map(it -> it.getClose().getId())
                .toList();
    }

    private List<String> sentReqIds() {
        awaitPendingRequests();
        return client.sentRequests().stream()
                .filter(Request::hasReq)
                .map(it -> it.getReq().getId())
                .toList();
    }

    private static NostrClientService.SubscribeOptions keepOpen() {
        return NostrClientService.SubscribeOptions.builder()
                .closeOnEndOfStream(false)
                .build();
    }
}
