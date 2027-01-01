package org.tbk.nostr.relay.starter;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.relay.NostrRelayPublisher;
import org.tbk.nostr.util.MoreEvents;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The simplest application is a working relay, on any web server.
 */
@SpringBootTest(classes = SimplestRelayApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
abstract class SimplestRelayApplicationTests {

    @TempDir
    static Path directory;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("org.tbk.nostr.store.url", () -> "jdbc:sqlite:" + directory.resolve("nostr.db"));
    }

    private final Signer signer = SimpleSigner.random();

    @LocalServerPort
    int port;

    @Autowired
    NostrRelayPublisher publisher;

    private TestClient connect() {
        return new TestClient("ws://localhost:" + port);
    }

    private Event note(String content) {
        return MoreEvents.createFinalizedTextNote(signer, content);
    }

    @Test
    void itShouldStoreAndServeEvents() {
        Event event = note("GM");
        try (TestClient alice = connect(); TestClient bob = connect()) {
            bob.subscribe();

            OkResponse ok = alice.send(event).next().getOk();
            assertThat(ok.getSuccess()).as(ok.getMessage()).isTrue();
            assertThat(ok.getEventId()).isEqualTo(event.getId());

            assertThat(bob.next().getEvent().getEvent()).isEqualTo(event);

            Response stored = alice.send("[\"REQ\",\"mine\",{\"authors\":[\"%s\"]}]".formatted(signer.getPublicKey().value.toHex())).next();
            assertThat(stored.getEvent().getEvent()).isEqualTo(event);
            assertThat(alice.next().getKindCase()).isEqualTo(Response.KindCase.EOSE);
        }
    }

    @Test
    void itShouldServeEventsOfTheApplication() {
        Event event = note("from the application");
        try (TestClient client = connect()) {
            client.subscribe();
            assertThat(publisher.publish(event).getSuccess()).isTrue();
            assertThat(client.next().getEvent().getEvent()).isEqualTo(event);
        }
    }

    @Test
    void itShouldRefuseInvalidEvents() {
        Event event = note("GM").toBuilder().setContent("forged").build();
        try (TestClient client = connect()) {
            assertThat(client.send(event).next().getOk().getMessage()).startsWith("invalid:");
        }
        assertThat(publisher.publish(event).getMessage()).startsWith("invalid:");
    }

    // longer than the default buffers of web servers
    @Test
    void itShouldAcceptLongMessages() {
        Event event = note("x".repeat(300_000));
        try (TestClient client = connect()) {
            assertThat(client.send(event).next().getOk().getSuccess()).isTrue();
        }
    }

    @Test
    void itShouldLeaveOtherRequestsToTheApplication() throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port)).build();
        assertThat(HttpClient.newHttpClient().send(request, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(404);
    }

    @Test
    void itShouldServeWebClientsOfOtherSites() {
        try (TestClient client = new TestClient("ws://localhost:" + port, "https://client.example.org")) {
            client.subscribe();
        }
    }
}
