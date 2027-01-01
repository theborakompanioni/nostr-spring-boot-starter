package org.tbk.nostr.example.embedded;

import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@TestPropertySource(properties = "org.tbk.nostr.relay.enabled=false")
class RelayOffTest extends EmbeddedRelayTestBase {

    @Test
    void itShouldBeAnOrdinaryApplication() throws Exception {
        assertThatThrownBy(() -> connect("/", null)).rootCause().hasMessageContaining("401");
        assertThat(sign("nobody subscribed")).isEqualTo(200);
        assertThat(get("/", "Authorization", LOGIN).body()).contains("nobody subscribed");
    }
}
