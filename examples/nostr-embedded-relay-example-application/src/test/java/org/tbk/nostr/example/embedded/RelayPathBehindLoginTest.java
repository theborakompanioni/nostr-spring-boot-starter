package org.tbk.nostr.example.embedded;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Only the path of the relay needs a login.
 */
@Import(LoginAtPath.class)
@TestPropertySource(properties = {"test.login-at=/relay", "org.tbk.nostr.relay.public-access=false", "org.tbk.nostr.relay.websocket-path=/relay", "org.tbk.nostr.nip11.enabled=true"})
class RelayPathBehindLoginTest extends EmbeddedRelayTestBase {

    @Test
    void itShouldNotServeSimilarPathsWithoutLogin() throws Exception {
        for (String path : new String[]{"/relay", "/relay/", "/%72elay"}) {
            assertThatThrownBy(() -> connect(path, null).close()).as(path).rootCause().hasMessageContaining("40");
            assertThat(get(path, "Accept", "application/nostr+json").statusCode()).as(path).isNotEqualTo(200);
        }
        connect("/relay", LOGIN).subscribe().close();
    }
}
