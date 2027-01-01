package org.tbk.nostr.example.embedded;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@TestPropertySource(properties = {"org.tbk.nostr.relay.public-access=false", "org.tbk.nostr.nip11.enabled=true"})
class RelayBehindLoginTest extends EmbeddedRelayTestBase {

    @Test
    void itShouldServeUsersOfTheApplicationOnly() throws Exception {
        assertThatThrownBy(() -> connect("/", null)).rootCause().hasMessageContaining("401");
        assertThat(get("/", "Accept", "application/nostr+json").statusCode()).isEqualTo(401);
        try (TestClient client = connect("/", LOGIN)) {
            client.subscribe();
        }
    }
}
