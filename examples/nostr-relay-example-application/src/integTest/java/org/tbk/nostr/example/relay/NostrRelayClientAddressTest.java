package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.relay.plugin.Decision;
import org.tbk.nostr.relay.plugin.MessagePolicy;
import org.tbk.nostr.relay.plugin.MessageRequest;

import java.net.InetAddress;
import java.util.Map;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

/**
 * The address plugins see if the client sends {@code X-Forwarded-For}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = {NostrRelayTestConfig.class, NostrRelayClientAddressTest.PluginConfig.class})
@ActiveProfiles({"test", "sqlite-test"})
class NostrRelayClientAddressTest {

    private static final String FORWARDED_FOR = "203.0.113.7";

    private static final String STRATEGY = "server.request.header.forwarded.strategy=";

    // the test client is none of them
    private static final String OTHER_PROXIES = "server.tomcat.remoteip.internal-proxies=10\\\\.1\\\\.\\\\d+\\\\.\\\\d+";

    static class AddressRecorder implements MessagePolicy {
        private volatile InetAddress address;

        @Override
        public Decision check(MessageRequest request) {
            address = request.client().address().orElse(null);
            return Decision.accept();
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class PluginConfig {
        @Bean
        AddressRecorder addressRecorder() {
            return new AddressRecorder();
        }
    }

    private static InetAddress addressOf(RelayUri relayUri, AddressRecorder recorder) {
        try (RawNostrClient client = RawNostrClient.connect(relayUri, Map.of("X-Forwarded-For", FORWARDED_FOR))) {
            client.send("[\"REQ\",\"sub\",{\"limit\":0}]").next(Response::hasEose);
        }
        return recorder.address;
    }

    @Nested
    @TestPropertySource(properties = STRATEGY + "none")
    class None {
        @Test
        void itShouldIgnoreTheHeader(@Autowired RelayUri relayUri, @Autowired AddressRecorder recorder) {
            assertThat(addressOf(relayUri, recorder).isLoopbackAddress(), is(true));
        }
    }

    @Nested
    @TestPropertySource(properties = STRATEGY + "web-server")
    class WebServer {
        @Test
        void itShouldUseTheHeader(@Autowired RelayUri relayUri, @Autowired AddressRecorder recorder) {
            assertThat(addressOf(relayUri, recorder).getHostAddress(), is(FORWARDED_FOR));
        }
    }

    @Nested
    @TestPropertySource(properties = {STRATEGY + "web-server", OTHER_PROXIES})
    class WebServerUntrustedProxy {
        @Test
        void itShouldIgnoreTheHeader(@Autowired RelayUri relayUri, @Autowired AddressRecorder recorder) {
            assertThat(addressOf(relayUri, recorder).isLoopbackAddress(), is(true));
        }
    }

    @Nested
    @TestPropertySource(properties = STRATEGY + "framework")
    class Framework {
        @Test
        void itShouldUseTheHeader(@Autowired RelayUri relayUri, @Autowired AddressRecorder recorder) {
            assertThat(addressOf(relayUri, recorder).getHostAddress(), is(FORWARDED_FOR));
        }
    }

    // the header of anyone counts: the relay must not be reachable around the proxy
    @Nested
    @TestPropertySource(properties = {STRATEGY + "framework", OTHER_PROXIES})
    class FrameworkUntrustedProxy {
        @Test
        void itShouldUseTheHeader(@Autowired RelayUri relayUri, @Autowired AddressRecorder recorder) {
            assertThat(addressOf(relayUri, recorder).getHostAddress(), is(FORWARDED_FOR));
        }
    }
}
