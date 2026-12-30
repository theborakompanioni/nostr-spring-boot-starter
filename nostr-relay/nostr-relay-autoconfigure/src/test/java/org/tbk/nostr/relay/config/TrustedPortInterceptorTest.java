package org.tbk.nostr.relay.config;

import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.jetty.servlet.JettyServletWebServerFactory;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.ForwardedRequestHeaders;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.server.servlet.ConfigurableServletWebServerFactory;
import org.springframework.boot.web.server.servlet.ServletWebServerFactory;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.TestSocketUtils;
import org.springframework.web.socket.WebSocketHandler;
import org.tbk.nostr.relay.support.plugin.TrustedPort;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.anEmptyMap;
import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.mock;

class TrustedPortInterceptorTest {

    private static final int TRUSTED_PORT = 8081;

    private static final Map<String, Object> TRUSTED = Map.of(TrustedPort.SESSION_ATTRIBUTE, true);

    static List<Supplier<ConfigurableServletWebServerFactory>> factories() {
        return List.of(TomcatServletWebServerFactory::new, JettyServletWebServerFactory::new);
    }

    /**
     * As a filter for forwarded headers does.
     */
    private static HttpServletRequest withLocalAddress(HttpServletRequest request, String address, int port) {
        return new HttpServletRequestWrapper(request) {
            @Override
            public String getLocalAddr() {
                return address;
            }

            @Override
            public int getLocalPort() {
                return port;
            }
        };
    }

    private static MockHttpServletRequest request(String remoteAddress, String localAddress, int localPort) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.setRemoteAddr(remoteAddress);
        request.setLocalAddr(localAddress);
        request.setLocalPort(localPort);
        return request;
    }

    private static Map<String, Object> handshake(int trustedPort, ServerHttpRequest request, Map<String, Object> attributes) {
        assertThat(new TrustedPortInterceptor(trustedPort)
                .beforeHandshake(request, mock(ServerHttpResponse.class), mock(WebSocketHandler.class), attributes), is(true));
        return attributes;
    }

    private static Map<String, Object> handshake(HttpServletRequest request) {
        return handshake(TRUSTED_PORT, new ServletServerHttpRequest(request), new HashMap<>());
    }

    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "::1"})
    void itShouldTrustLocalhostOnTheTrustedPort(String remoteAddress) {
        assertThat(handshake(request(remoteAddress, "127.0.0.1", TRUSTED_PORT)), is(TRUSTED));
    }

    @ParameterizedTest
    @CsvSource({
            "127.0.0.1, 127.0.0.1, 8080",
            "192.0.2.1, 127.0.0.1, 8081",
            "192.0.2.1, 127.0.0.1, 8080",
            // the main port may have the same number, on another address
            "127.0.0.1, 192.0.2.10, 8081",
            "127.0.0.1, 127.0.0.2, 8081",
            "127.0.0.1, ::1, 8081"
    })
    void itShouldNotTrustOthers(String remoteAddress, String localAddress, int localPort) {
        assertThat(handshake(request(remoteAddress, localAddress, localPort)), is(anEmptyMap()));
    }

    @ParameterizedTest
    @NullAndEmptySource
    void itShouldNotTrustWithoutALocalAddress(String localAddress) {
        assertThat(handshake(request("127.0.0.1", localAddress, TRUSTED_PORT)), is(anEmptyMap()));
    }

    @Test
    void itShouldNotTrustAnUnresolvedAddress() {
        assertThat(handshake(request("client.invalid", "127.0.0.1", TRUSTED_PORT)), is(anEmptyMap()));
    }

    @Test
    void itShouldNotTrustWithoutAServletRequest() {
        assertThat(handshake(TRUSTED_PORT, mock(ServerHttpRequest.class), new HashMap<>()), is(anEmptyMap()));
    }

    @Test
    void itShouldIgnoreForwardedLocalAddresses() {
        HttpServletRequest main = request("127.0.0.1", "127.0.0.1", 8080);
        HttpServletRequest trusted = request("127.0.0.1", "127.0.0.1", TRUSTED_PORT);

        assertThat(handshake(withLocalAddress(withLocalAddress(main, "127.0.0.1", TRUSTED_PORT), "127.0.0.1", TRUSTED_PORT)), is(anEmptyMap()));
        assertThat(handshake(withLocalAddress(trusted, "192.0.2.10", 8080)), is(TRUSTED));
    }

    // e.g. copied from the HTTP session
    @Test
    void itShouldReplaceAnExistingAttribute() {
        ServerHttpRequest main = new ServletServerHttpRequest(request("127.0.0.1", "127.0.0.1", 8080));

        assertThat(handshake(TRUSTED_PORT, main, new HashMap<>(TRUSTED)), is(anEmptyMap()));
    }

    @ParameterizedTest
    @MethodSource("factories")
    void itShouldWorkWithTheWebServer(Supplier<ConfigurableServletWebServerFactory> factories) throws IOException, InterruptedException {
        int port = TestSocketUtils.findAvailableTcpPort();
        String[] forwarded = {"X-Forwarded-For", "127.0.0.1", "X-Forwarded-Host", "127.0.0.1", "X-Forwarded-Port", String.valueOf(TRUSTED_PORT)};

        assertThat(connect(factories.get(), port, port), is(TRUSTED));
        assertThat(connect(factories.get(), port, port, forwarded), is(TRUSTED));
        assertThat(connect(factories.get(), port, port, "X-Forwarded-For", "192.0.2.1"), is(anEmptyMap()));
        assertThat(connect(factories.get(), port, TRUSTED_PORT, forwarded), is(anEmptyMap()));
    }

    private static Map<String, Object> connect(ConfigurableServletWebServerFactory factory, int port, int trustedPort, String... headers) throws IOException, InterruptedException {
        Map<String, Object> attributes = new ConcurrentHashMap<>();
        HttpServlet servlet = new HttpServlet() {
            @Override
            protected void doGet(HttpServletRequest request, HttpServletResponse response) {
                attributes.putAll(handshake(trustedPort, new ServletServerHttpRequest(request), new HashMap<>()));
            }
        };
        factory.setPort(port);
        factory.setForwardedRequestHeaders(ForwardedRequestHeaders.X_FORWARDED_WITHOUT_PREFIX);
        WebServer server = ((ServletWebServerFactory) factory)
                .getWebServer(context -> context.addServlet("test", servlet).addMapping("/"));
        server.start();
        try (HttpClient client = HttpClient.newHttpClient()) {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/"));
            if (headers.length > 0) {
                request.headers(headers);
            }
            assertThat(client.send(request.build(), HttpResponse.BodyHandlers.discarding()).statusCode(), is(200));
            return attributes;
        } finally {
            server.stop();
        }
    }
}
