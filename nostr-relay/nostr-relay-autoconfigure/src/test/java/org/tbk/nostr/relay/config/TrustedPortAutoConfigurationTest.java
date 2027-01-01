package org.tbk.nostr.relay.config;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jetty.servlet.JettyServletWebServerFactory;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.util.LambdaSafe;
import org.springframework.boot.web.server.WebServerException;
import org.springframework.boot.web.server.WebServer;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.boot.web.server.servlet.ConfigurableServletWebServerFactory;
import org.springframework.boot.web.server.servlet.ServletWebServerFactory;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.TestSocketUtils;

import java.io.IOException;
import java.net.*;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Collections;
import java.util.List;
import java.util.function.Supplier;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class TrustedPortAutoConfigurationTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(TrustedPortAutoConfiguration.class));

    static List<Supplier<ConfigurableServletWebServerFactory>> factories() {
        return List.of(TomcatServletWebServerFactory::new, JettyServletWebServerFactory::new);
    }

    private static WebServer startCustomized(ApplicationContext context, ConfigurableServletWebServerFactory factory) {
        factory.setPort(0);
        LambdaSafe.callbacks(WebServerFactoryCustomizer.class, context.getBeansOfType(WebServerFactoryCustomizer.class).values(), factory)
                .invoke(it -> it.customize(factory));
        WebServer server = ((ServletWebServerFactory) factory).getWebServer();
        server.start();
        return server;
    }

    private static int get(String host, int port) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://" + host + ":" + port + "/")).build();
        try (HttpClient client = HttpClient.newHttpClient()) {
            return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"unrelated=", "org.tbk.nostr.relay.trusted-port="})
    void itShouldOpenNothingUnlessSet(String property) {
        runner.withPropertyValues(property).run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(context.getBeansOfType(WebServerFactoryCustomizer.class).values(), is(empty()));
        });
    }

    @ParameterizedTest
    @MethodSource("factories")
    void itShouldOpenThePort(Supplier<ConfigurableServletWebServerFactory> factory) {
        int trusted = TestSocketUtils.findAvailableTcpPort();
        runner.withPropertyValues("org.tbk.nostr.relay.trusted-port=" + trusted).run(context -> {
            WebServer server = startCustomized(context, factory.get());
            try {
                assertThat(server.getPort(), is(not(trusted)));
                assertThat(get("127.0.0.1", server.getPort()), is(404));
                assertThat(get("127.0.0.1", trusted), is(404));
            } finally {
                server.stop();
            }
        });
    }

    @ParameterizedTest
    @MethodSource("factories")
    void itShouldListenOnLoopbackOnly(Supplier<ConfigurableServletWebServerFactory> factory) throws SocketException {
        InetAddress other = Collections.list(NetworkInterface.getNetworkInterfaces()).stream()
                .filter(it -> {
                    try {
                        return it.isUp();
                    } catch (SocketException e) {
                        return false;
                    }
                })
                .flatMap(it -> Collections.list(it.getInetAddresses()).stream())
                .filter(it -> it instanceof Inet4Address && !it.isLoopbackAddress())
                .findFirst()
                .orElse(null);
        assumeTrue(other != null, "no non-loopback address");

        int trusted = TestSocketUtils.findAvailableTcpPort();
        runner.withPropertyValues("org.tbk.nostr.relay.trusted-port=" + trusted).run(context -> {
            WebServer server = startCustomized(context, factory.get());
            try {
                assertThrows(ConnectException.class, () -> get(other.getHostAddress(), trusted));
            } finally {
                server.stop();
            }
        });
    }

    @ParameterizedTest
    @MethodSource("factories")
    void itShouldFailStartupIfThePortIsInUse(Supplier<ConfigurableServletWebServerFactory> factory) {
        int trusted = TestSocketUtils.findAvailableTcpPort();
        runner.withPropertyValues("org.tbk.nostr.relay.trusted-port=" + trusted).run(context -> {
            HttpServer occupied = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), trusted), 0);
            occupied.start();
            try {
                assertThrows(WebServerException.class, () -> startCustomized(context, factory.get()));
            } finally {
                occupied.stop(0);
            }
        });
    }

    @Test
    void itShouldWorkWithoutTomcat() {
        int trusted = TestSocketUtils.findAvailableTcpPort();
        runner.withClassLoader(new FilteredClassLoader("org.springframework.boot.tomcat", "org.apache.catalina", "org.apache.coyote"))
                .withPropertyValues("org.tbk.nostr.relay.trusted-port=" + trusted)
                .run(context -> {
                    assertThat(context.getStartupFailure(), is(nullValue()));
                    assertThat(context.getBeansOfType(WebServerFactoryCustomizer.class).values(), hasSize(1));
                });
    }

    @Test
    void itShouldWorkWithoutJetty() {
        int trusted = TestSocketUtils.findAvailableTcpPort();
        runner.withClassLoader(new FilteredClassLoader("org.springframework.boot.jetty", "org.eclipse.jetty"))
                .withPropertyValues("org.tbk.nostr.relay.trusted-port=" + trusted)
                .run(context -> {
                    assertThat(context.getStartupFailure(), is(nullValue()));
                    assertThat(context.getBeansOfType(WebServerFactoryCustomizer.class).values(), hasSize(1));
                });
    }
}
