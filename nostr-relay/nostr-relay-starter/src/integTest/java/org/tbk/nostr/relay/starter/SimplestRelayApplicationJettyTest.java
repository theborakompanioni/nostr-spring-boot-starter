package org.tbk.nostr.relay.starter;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

class SimplestRelayApplicationJettyTest extends SimplestRelayApplicationTests {

    @Autowired
    ServletWebServerApplicationContext context;

    @Test
    void itShouldRunOnJetty() {
        assertThat(context.getWebServer().getClass().getSimpleName()).contains("Jetty");
    }
}
