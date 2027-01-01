package org.tbk.nostr.example.embedded;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import java.net.http.WebSocketHandshakeException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The path of the relay, and the rule for it, end with a slash.
 */
@Import(LoginAtPath.class)
@TestPropertySource(properties = {"test.login-at=/relay/", "org.tbk.nostr.relay.public-access=false", "org.tbk.nostr.relay.websocket-path=/relay/", "org.tbk.nostr.nip11.enabled=true"})
class RelayPathWithSlashBehindLoginTest extends EmbeddedRelayTestBase {

    @Test
    void itShouldServeUsers() {
        connect("/relay/", LOGIN).subscribe().close();
    }

    @Test
    void itShouldNotServeOthers() throws Exception {
        for (String path : new String[]{"/relay", "/relay/", "/relay//"}) {
            assertThatThrownBy(() -> connect(path, null).close()).as(path).hasCauseInstanceOf(WebSocketHandshakeException.class);
            assertThat(get(path, "Accept", "application/nostr+json").statusCode()).as(path).isNotEqualTo(200);
        }
    }
}
