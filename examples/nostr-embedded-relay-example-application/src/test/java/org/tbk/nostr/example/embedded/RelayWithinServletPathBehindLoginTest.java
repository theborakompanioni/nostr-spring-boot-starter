package org.tbk.nostr.example.embedded;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import java.net.http.WebSocketHandshakeException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The relay and the home page share a path that needs a login.
 */
@Import(LoginAtPath.class)
@TestPropertySource(properties = {"test.login-at=/", "org.tbk.nostr.relay.public-access=false", "spring.mvc.servlet.path=/mvc", "org.tbk.nostr.nip11.enabled=true"})
class RelayWithinServletPathBehindLoginTest extends EmbeddedRelayTestBase {

    @Test
    void itShouldServeUsers() throws Exception {
        assertThat(get("/mvc/", "Authorization", LOGIN).body()).startsWith("<h1>Guestbook</h1>");
        connect("/mvc/", LOGIN).subscribe().close();
    }

    @Test
    void itShouldNotServeOthers() throws Exception {
        assertThat(get("/mvc/").statusCode()).isEqualTo(401);
        for (String path : new String[]{"/mvc", "/mvc/", "/mvc//"}) {
            assertThatThrownBy(() -> connect(path, null).close()).as(path).hasCauseInstanceOf(WebSocketHandshakeException.class);
            assertThat(get(path, "Accept", "application/nostr+json").statusCode()).as(path).isNotEqualTo(200);
        }
    }
}
