package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip1;
import org.tbk.nostr.nips.Nip42;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.proto.json.JsonWriter;
import org.tbk.nostr.relay.plugin.*;
import org.tbk.nostr.util.MoreEvents;

import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.tbk.nostr.example.relay.NostrRelayNip62TestBase.*;

/**
 * Plugins on the wire. What they do is set by each test.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = {NostrRelayTestConfig.class, NostrRelayPluginApiTest.PluginConfig.class})
@ActiveProfiles({"test", "sqlite-test", "nip42-test"})
class NostrRelayPluginApiTest {

    // ephemeral, i.e. not stored even without a handler
    private static final int JOIN = 28934;

    // a regular event without a handler
    private static final int REGULAR_COMMAND = 9021;

    private static final String INTERNAL_ERROR = "error: Internal error.";

    static class TestPublishPolicy implements PublishPolicy {
        private volatile Function<PublishRequest, Decision> behaviour;

        @Override
        public Decision check(PublishRequest request) {
            return behaviour.apply(request);
        }
    }

    static class TestMessagePolicy implements MessagePolicy {
        private volatile Function<MessageRequest, Decision> behaviour;

        @Override
        public Decision check(MessageRequest request) {
            return behaviour.apply(request);
        }
    }

    static class TestCommandHandler implements CommandHandler {
        private volatile Function<PublishRequest, Reply> behaviour;

        @Override
        public Set<Integer> kinds() {
            return Set.of(JOIN, REGULAR_COMMAND);
        }

        @Override
        public Reply handle(PublishRequest request) {
            return behaviour.apply(request);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class PluginConfig {
        @Bean
        TestPublishPolicy testPublishPolicy() {
            return new TestPublishPolicy();
        }

        @Bean
        TestMessagePolicy testMessagePolicy() {
            return new TestMessagePolicy();
        }

        @Bean
        TestCommandHandler testCommandHandler() {
            return new TestCommandHandler();
        }
    }

    @Autowired
    private RelayUri relayUri;

    @Autowired
    private TestPublishPolicy publishPolicy;

    @Autowired
    private TestMessagePolicy messagePolicy;

    @Autowired
    private TestCommandHandler commandHandler;

    private final Signer signer = SimpleSigner.random();

    @BeforeEach
    void reset() {
        publishPolicy.behaviour = request -> Decision.accept();
        messagePolicy.behaviour = request -> Decision.accept();
        commandHandler.behaviour = request -> Reply.ok("info: welcome!");
    }

    private Event command(int kind) {
        return MoreEvents.finalize(signer, Nip1.createTextNote(signer.getPublicKey(), "secret").setKind(kind));
    }

    private static void assertAccepted(OkResponse ok, String message) {
        assertThat(ok.getMessage(), is(message));
        assertThat(ok.getSuccess(), is(true));
    }

    private static void assertRefused(OkResponse ok, String message) {
        assertThat(ok.getMessage(), is(message));
        assertThat(ok.getSuccess(), is(false));
    }

    @ParameterizedTest
    @ValueSource(ints = {JOIN, REGULAR_COMMAND})
    void itShouldNeitherStoreNorPassOnCommands(int kind) {
        String filter = "{\"authors\":[\"%s\"]}".formatted(signer.getPublicKey().value.toHex());
        try (RawNostrClient subscriber = RawNostrClient.connect(relayUri); RawNostrClient client = RawNostrClient.connect(relayUri)) {
            subscriber.send("[\"REQ\",\"live\",%s]".formatted(filter));
            subscriber.next(Response::hasEose);

            assertAccepted(publish(client, command(kind)), "info: welcome!");
            Event note = note(signer, "GM", now());
            assertAccepted(publish(client, note), "");

            // the command would have arrived first
            assertThat(subscriber.next(Response::hasEvent).getEvent().getEvent(), is(note));
            assertThat(query(client, filter), contains(note));
        }
    }

    @Test
    void itShouldHandleCommandsOfAuthorsNotOnTheList() {
        publishPolicy.behaviour = request -> Decision.notAllowed("not on the list.");
        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            assertRefused(publish(client, note(signer, "GM", now())), "blocked: not on the list.");
            assertAccepted(publish(client, command(JOIN)), "info: welcome!");
        }
    }

    @Test
    void itShouldRefuseCommandsOfBannedAuthors() {
        AtomicInteger handled = new AtomicInteger();
        publishPolicy.behaviour = request -> Decision.blocked("banned.");
        commandHandler.behaviour = request -> Reply.ok("handled " + handled.incrementAndGet());
        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            assertRefused(publish(client, command(JOIN)), "blocked: banned.");
        }
        assertThat(handled.get(), is(0));
    }

    @Test
    void itShouldCountInvalidMessages() {
        AtomicInteger messages = new AtomicInteger();
        messagePolicy.behaviour = request -> messages.incrementAndGet() > 3
                ? Decision.rateLimited("slow down.")
                : Decision.accept();
        Event forged = note(signer, "GM", now()).toBuilder().setContent("changed").build();
        String malformedReq = "[\"REQ\",\"sub\",{\"limit\":\"x\"}]";
        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            assertThat(publish(client, forged).getMessage(), startsWith("invalid:"));
            assertThat(client.send("not json").next(Response::hasNotice).getNotice().getMessage(), not(startsWith("rate-limited:")));
            assertThat(client.send(malformedReq).next(Response::hasClosed).getClosed().getMessage(), startsWith("invalid:"));

            assertRefused(publish(client, forged), "rate-limited: slow down.");
            assertThat(client.send("not json").next(Response::hasNotice).getNotice().getMessage(), is("rate-limited: slow down."));
            assertThat(client.send(malformedReq).next(Response::hasClosed).getClosed().getMessage(), is("rate-limited: slow down."));
        }
    }

    @Test
    void itShouldAcceptAfterLogin() {
        publishPolicy.behaviour = request -> request.client().authenticatedKeys().contains(request.author())
                ? Decision.accept()
                : Decision.authRequired("log in first.");
        Event note = note(signer, "GM", now());
        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            // sent to every client
            client.next(Response::hasAuth);

            List<Response> responses = client.send(note).until(Response::hasOk);
            assertThat(responses.stream().map(Response::getKindCase).toList(), contains(Response.KindCase.AUTH, Response.KindCase.OK));
            assertRefused(responses.getLast().getOk(), "auth-required: log in first.");

            String challenge = responses.getFirst().getAuth().getChallenge();
            Event auth = MoreEvents.finalize(signer, Nip42.createAuthEvent(signer.getPublicKey(), challenge, relayUri));
            client.send("[\"AUTH\",%s]".formatted(JsonWriter.toJson(auth)));
            assertThat(client.next(Response::hasOk).getOk().getSuccess(), is(true));

            assertAccepted(publish(client, note), "");
        }
    }

    @Test
    void itShouldSurviveFailingPlugins() {
        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            publishPolicy.behaviour = request -> {
                throw new IllegalStateException("on purpose");
            };
            assertRefused(publish(client, note(signer, "GM", now())), INTERNAL_ERROR);
            publishPolicy.behaviour = request -> Decision.accept();

            messagePolicy.behaviour = request -> {
                throw new IllegalStateException("on purpose");
            };
            assertRefused(publish(client, note(signer, "GM", now())), INTERNAL_ERROR);
            assertThat(client.send("[\"REQ\",\"sub\",{}]").next(Response::hasClosed).getClosed().getMessage(), is(INTERNAL_ERROR));
            assertThat(client.send("not json").next(Response::hasNotice).getNotice().getMessage(), is(INTERNAL_ERROR));
            messagePolicy.behaviour = request -> Decision.accept();

            commandHandler.behaviour = request -> {
                throw new IllegalStateException("on purpose");
            };
            assertRefused(publish(client, command(JOIN)), INTERNAL_ERROR);

            assertAccepted(publish(client, note(signer, "still here", now())), "");
        }
    }
}
