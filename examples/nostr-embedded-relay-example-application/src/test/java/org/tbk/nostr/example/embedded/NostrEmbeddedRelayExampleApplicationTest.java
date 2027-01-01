package org.tbk.nostr.example.embedded;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.util.MoreEvents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The application works as before, and is a relay at the path of its home page.
 */
@TestPropertySource(properties = {"org.tbk.nostr.nip11.enabled=true", "org.tbk.nostr.nip11.relay-info.name=guestbook"})
class NostrEmbeddedRelayExampleApplicationTest extends EmbeddedRelayTestBase {

    @Test
    void itShouldKeepTheLoginOfTheApplication() throws Exception {
        assertThat(get("/").statusCode()).isEqualTo(401);
        assertThat(get("/api/guestbook").statusCode()).isEqualTo(401);
        assertThat(get("/", "Accept", "text/html").headers().firstValue("Location").orElse("")).endsWith("/login");
        assertThat(get("/", "Authorization", LOGIN).body()).startsWith("<h1>Guestbook</h1>");
        // not a websocket handshake
        assertThat(get("/api/guestbook", "Accept", "application/nostr+json").statusCode()).isEqualTo(401);
    }

    @Test
    void itShouldKeepTheWebSocketOfTheApplication() {
        assertThatThrownBy(() -> connect("/echo", null)).rootCause().hasMessageContaining("401");
        try (TestClient client = connect("/echo", LOGIN)) {
            assertThat(client.send("hi").nextMessage()).isEqualTo("echo hi");
        }
    }

    @Test
    void itShouldServeRelayInformation() throws Exception {
        assertThat(get("/", "Accept", "application/nostr+json").body()).contains("\"name\":\"guestbook\"");
    }

    @Test
    void itShouldPublishMessagesOfTheGuestbook() throws Exception {
        try (TestClient client = connect("/", null).subscribe()) {
            assertThat(sign("hello from the page")).isEqualTo(200);
            assertThat(client.next().getEvent().getEvent().getContent()).isEqualTo("hello from the page");
        }
    }

    @Test
    void itShouldReactToReceivedEvents() throws Exception {
        Event event = MoreEvents.createFinalizedTextNote(SimpleSigner.random(), "hello from nostr");
        try (TestClient client = connect("/", null)) {
            assertThat(client.send(event).next().getOk().getSuccess()).isTrue();
            // sending it again is no news
            assertThat(client.send(event).next().getOk().getMessage()).startsWith("duplicate:");
        }
        assertThat(get("/api/guestbook", "Authorization", LOGIN).body()).containsOnlyOnce("hello from nostr");
    }
}
