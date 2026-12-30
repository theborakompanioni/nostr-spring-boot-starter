package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.util.TestSocketUtils;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.OkResponse;

import java.util.Map;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.not;
import static org.tbk.nostr.example.relay.NostrRelayNip62TestBase.*;

/**
 * The trusted port is opened once, also with a management server on a port of its own. Clients of the main port are
 * never trusted, whatever the forwarded headers say.
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "org.tbk.nostr.relay.plugin.rate-limit.enabled=true",
                "org.tbk.nostr.relay.plugin.rate-limit.events-per-ip.per-minute=1",
                "org.tbk.nostr.relay.plugin.rate-limit.events-per-ip.burst=2",
                "org.tbk.nostr.relay.plugin.rate-limit.requests-per-ip.per-minute=1",
                "org.tbk.nostr.relay.plugin.rate-limit.requests-per-ip.burst=2"
        }
)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "sqlite-test"})
final class NostrRelayTrustedPortTest {

    private static final String STRATEGY = "server.request.header.forwarded.strategy=";

    private NostrRelayTrustedPortTest() {
    }

    // once per application context: the contexts of the nested classes stay open, a shared port would be in use
    @DynamicPropertySource
    static void trustedPort(DynamicPropertyRegistry registry) {
        int port = TestSocketUtils.findAvailableTcpPort();
        registry.add("org.tbk.nostr.relay.trusted-port", () -> port);
    }

    abstract static class Tests {
        @Autowired
        RelayUri relayUri;

        @Autowired
        Environment environment;

        @Value("${org.tbk.nostr.relay.trusted-port}")
        int trustedPort;

        @Test
        void itShouldNotLimitTheTrustedPort() {
            RelayUri trusted = RelayUri.parse("ws://127.0.0.1:%d".formatted(trustedPort));
            try (RawNostrClient client = RawNostrClient.connect(trusted)) {
                for (int i = 0; i < 5; i++) {
                    OkResponse ok = publish(client, note(SimpleSigner.random(), "GM " + i, now()));
                    assertThat(ok.getMessage(), ok.getSuccess(), is(true));
                }
            }
        }

        @Test
        void itShouldLimitTheMainPort() {
            Map<String, String> headers = Map.of(
                    "X-Forwarded-For", "127.0.0.1",
                    "X-Forwarded-Port", String.valueOf(trustedPort),
                    "Forwarded", "for=127.0.0.1;by=\"127.0.0.1:%d\"".formatted(trustedPort)
            );
            try (RawNostrClient client = RawNostrClient.connect(relayUri, headers)) {
                assertThat(publish(client, note(SimpleSigner.random(), "GM 1", now())).getSuccess(), is(true));
                assertThat(publish(client, note(SimpleSigner.random(), "GM 2", now())).getSuccess(), is(true));

                OkResponse refused = publish(client, note(SimpleSigner.random(), "GM 3", now()));
                assertThat(refused.getSuccess(), is(false));
                assertThat(refused.getMessage(), is("rate-limited: too many events, slow down."));
            }
        }

        @Test
        void itShouldStartWithAManagementServerOnAnotherPort() {
            String managementPort = environment.getProperty("local.management.port");
            assertThat(managementPort == null, is(false));
            assertThat(managementPort, is(not(environment.getProperty("local.server.port"))));
            assertThat(managementPort, is(not(String.valueOf(trustedPort))));
        }
    }

    @Nested
    @TestPropertySource(properties = STRATEGY + "none")
    class None extends Tests {
    }

    @Nested
    @TestPropertySource(properties = STRATEGY + "web-server")
    class WebServer extends Tests {
    }

    @Nested
    @TestPropertySource(properties = STRATEGY + "framework")
    class Framework extends Tests {
    }

    @Nested
    @TestPropertySource(properties = {STRATEGY + "framework", "server.request.header.forwarded.naming=rfc-7239"})
    class FrameworkRfc7239 extends Tests {
    }
}
