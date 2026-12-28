package org.tbk.nostr.store.internal;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RelayUrlsTest {

    @Test
    void itShouldGiveOneRelayOneUrl() {
        for (String url : List.of("wss://relay.example.com", "WSS://Relay.Example.COM/", " wss://relay.example.com:443// ",
                "wss://relay.example.com#fragment")) {
            assertThat(RelayUrls.normalize(url)).as(url).isEqualTo("wss://relay.example.com");
        }
        assertThat(RelayUrls.normalize("ws://relay.example.com:80/Path/")).isEqualTo("ws://relay.example.com/Path");
    }

    @Test
    void itShouldKeepWhatTellsRelaysApart() {
        assertThat(RelayUrls.normalize("ws://relay.example.com")).isEqualTo("ws://relay.example.com");
        assertThat(RelayUrls.normalize("wss://relay.example.com:80")).isEqualTo("wss://relay.example.com:80");
        assertThat(RelayUrls.normalize("ws://relay.example.com:443")).isEqualTo("ws://relay.example.com:443");
        assertThat(RelayUrls.normalize("wss://relay.example.com/a/?b=C")).isEqualTo("wss://relay.example.com/a?b=C");
    }

    @Test
    void itShouldRefuseWhatIsNoWebsocketUrl() {
        for (String url : List.of("https://relay.example.com", "relay.example.com", "wss://", "wss:relay", "wss://relay example.com", "")) {
            assertThatThrownBy(() -> RelayUrls.normalize(url)).as(url).isInstanceOf(IllegalArgumentException.class);
        }
    }
}
