package org.tbk.nostr.relay.starter;

import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletRegistrationBean;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.relay.NostrRelayPublisher;
import org.tbk.nostr.relay.NostrWebSocketHandler;
import org.tbk.nostr.relay.handler.ConnectionEstablishedHandler;
import org.tbk.nostr.util.MoreEvents;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Starts applications with real servers, and looks at what they say.
 */
@ExtendWith(OutputCaptureExtension.class)
class RelayStartupTest {

    @TempDir
    Path directory;

    @Configuration(proxyBeanMethods = false)
    @EnableWebSocket
    @EnableAutoConfiguration
    static class OwnWebSocketApplication implements WebSocketConfigurer {
        @Value("${chat.path:/chat}")
        String path;

        @Override
        public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
            registry.addHandler(new TextWebSocketHandler(), path);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class MovedServletApplication {
        @Bean
        DispatcherServletRegistrationBean dispatcherServletRegistration(DispatcherServlet servlet) {
            return new DispatcherServletRegistrationBean(servlet, "/mvc");
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration
    static class ShopApplication {
        final BlockingQueue<Map<String, Object>> attributes = new LinkedBlockingQueue<>();

        @Bean
        FilterRegistrationBean<Filter> cart() {
            FilterRegistrationBean<Filter> registration = new FilterRegistrationBean<>((request, response, chain) -> {
                ((HttpServletRequest) request).getSession().setAttribute("cart", "secret");
                chain.doFilter(request, response);
            });
            registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
            return registration;
        }

        @Bean
        ConnectionEstablishedHandler attributes() {
            return session -> attributes.add(Map.copyOf(session.getAttributes()));
        }
    }

    private ConfigurableApplicationContext run(Class<?> application, String... properties) {
        List<String> all = new ArrayList<>(List.of(properties));
        all.add("server.port=0");
        if (all.stream().noneMatch(it -> it.startsWith("org.tbk.nostr.store.url="))) {
            all.add("org.tbk.nostr.store.url=jdbc:sqlite:" + directory.resolve("nostr.db"));
        }
        SpringApplication app = new SpringApplicationBuilder(application).application();
        return app.run(all.stream().map(it -> "--" + it).toArray(String[]::new));
    }

    private static String uri(ConfigurableApplicationContext context, String path) {
        return "ws://localhost:" + ((WebServerApplicationContext) context).getWebServer().getPort() + path;
    }

    @Test
    void itShouldBeSwitchedOffWithOneSetting() {
        try (ConfigurableApplicationContext context = run(SimplestRelayApplication.class, "org.tbk.nostr.relay.enabled=false")) {
            assertThat(context.getBeansOfType(NostrWebSocketHandler.class)).isEmpty();
            assertThat(context.getBeansOfType(NostrRelayPublisher.class)).isEmpty();
            assertThat(context.getBeanDefinitionNames()).noneMatch(it -> it.startsWith("nostrRelay"));
            String uri = uri(context, "/");
            assertThatThrownBy(() -> new TestClient(uri).close());
        }
    }

    @Test
    void itShouldServeTheRelayAtAnotherPath(CapturedOutput output) {
        try (ConfigurableApplicationContext context = run(SimplestRelayApplication.class,
                "server.servlet.context-path=/app", "org.tbk.nostr.relay.websocket-path=/relay")) {
            assertThat(output).contains("The nostr relay is served at '/app/relay'");
            for (String path : List.of("/app/relay", "/app/relay?utm_source=x")) {
                try (TestClient client = new TestClient(uri(context, path))) {
                    client.subscribe();
                }
            }
            for (String path : List.of("/app/", "/app/relay/", "/app/relay/other", "/app/relays")) {
                assertThatThrownBy(() -> new TestClient(uri(context, path)).close());
            }
        }
    }

    @Test
    void itShouldSayWhatToDoWithoutADatabase(CapturedOutput output) {
        try (ConfigurableApplicationContext context = run(SimplestRelayApplication.class, "org.tbk.nostr.store.url=")) {
            assertThat(output).contains("There is no database to store events in: set 'org.tbk.nostr.store.url'");
            try (TestClient client = new TestClient(uri(context, "/"))) {
                client.send(MoreEvents.createFinalizedTextNote(SimpleSigner.random(), "GM"));
                assertThat(client.next().getOk().getMessage()).startsWith("error:");
            }
        }
    }

    @Test
    void itShouldSayWhatToDoWithoutAStore(CapturedOutput output) {
        assertThatThrownBy(() -> run(SimplestRelayApplication.class, "org.tbk.nostr.store.enabled=false"));
        assertThat(output)
                .contains("APPLICATION FAILED TO START")
                .contains("The nostr relay cannot start: It does not know where to keep events.")
                .contains("Add 'nostr-store-starter' and set 'org.tbk.nostr.store.url'")
                .doesNotContain("\tat ");
    }

    @Test
    void itShouldSayWhatToDoIfAWebSocketHasTheSamePath(CapturedOutput output) {
        assertThatThrownBy(() -> run(OwnWebSocketApplication.class, "chat.path=/relay", "org.tbk.nostr.relay.websocket-path=/relay"));
        assertThat(output).contains("The application has a websocket of its own at '/relay'")
                .contains("Set 'org.tbk.nostr.relay.websocket-path' to another path").doesNotContain("e.g. '/relay'");
    }

    @Test
    void itShouldServeOtherWebSocketsOfTheApplication() {
        try (ConfigurableApplicationContext context = run(OwnWebSocketApplication.class)) {
            new TestClient(uri(context, "/chat")).close();
            try (TestClient client = new TestClient(uri(context, "/"))) {
                client.subscribe();
            }
        }
    }

    @Test
    void itShouldStayOutOfApplicationsWithoutAWebServer(CapturedOutput output) {
        SpringApplication app = new SpringApplicationBuilder(SimplestRelayApplication.class).web(WebApplicationType.NONE).application();
        try (ConfigurableApplicationContext context = app.run("--org.tbk.nostr.store.url=jdbc:sqlite::memory:")) {
            assertThat(context.getBeansOfType(NostrWebSocketHandler.class)).isEmpty();
        }
        assertThat(output).doesNotContain("ERROR");
    }

    @Test
    void itShouldRefuseWebClientsOfOtherSitesBehindTheSecurityOfTheApplication() {
        try (ConfigurableApplicationContext context = run(SimplestRelayApplication.class, "org.tbk.nostr.relay.public-access=false")) {
            String uri = uri(context, "/");
            assertThatThrownBy(() -> new TestClient(uri, "https://evil.example.org").close()).hasStackTraceContaining("403");
            new TestClient(uri, uri.replace("ws:", "http:").replaceFirst("/$", "")).close();
        }
    }

    @Test
    void itShouldBeServedWithinTheServletPath(CapturedOutput output) {
        try (ConfigurableApplicationContext context = run(SimplestRelayApplication.class,
                "spring.mvc.servlet.path=/mvc", "org.tbk.nostr.relay.websocket-path=/relay")) {
            assertThat(output).contains("The nostr relay is served at '/mvc/relay'");
            new TestClient(uri(context, "/mvc/relay")).subscribe().close();
        }
        try (ConfigurableApplicationContext context = run(SimplestRelayApplication.class, "spring.mvc.servlet.path=/mvc")) {
            new TestClient(uri(context, "/mvc/")).subscribe().close();
        }
    }

    @Test
    void itShouldFollowTheServletIfItIsMovedInCode(CapturedOutput output) {
        try (ConfigurableApplicationContext context = run(MovedServletApplication.class, "org.tbk.nostr.relay.websocket-path=/relay")) {
            assertThat(output).contains("The nostr relay is served at '/mvc/relay'");
            new TestClient(uri(context, "/mvc/relay")).subscribe().close();
            assertThatThrownBy(() -> new TestClient(uri(context, "/relay")).close());
        }
    }

    @Test
    void itShouldNotKeepTheHttpSessionOfTheApplication() throws InterruptedException {
        try (ConfigurableApplicationContext context = run(ShopApplication.class);
             TestClient ignored = new TestClient(uri(context, "/"))) {
            assertThat(context.getBean(ShopApplication.class).attributes.poll(10, TimeUnit.SECONDS))
                    .isNotNull().doesNotContainKeys("cart", "HTTP.SESSION.ID");
        }
    }

    @Test
    void itShouldSayWhatToDoIfAWebSocketHasTheDefaultPath(CapturedOutput output) {
        assertThatThrownBy(() -> run(OwnWebSocketApplication.class, "chat.path=/"));
        assertThat(output).contains("The application has a websocket of its own at '/'");
    }

    @Test
    void itShouldSayWhatToDoIfThePathIsNotPlain(CapturedOutput output) {
        for (String path : List.of("/relay/**", "/{relay", "/relay?x=1", "/relay#x", "/relay;a=b", "/rel%61y", "/../relay", "//relay", "/re lay")) {
            assertThatThrownBy(() -> run(SimplestRelayApplication.class, "org.tbk.nostr.relay.websocket-path=" + path));
            assertThat(output).contains("'websocketPath' must be a plain path, e.g. '/relay'").contains("wildcards").contains(": '%s'".formatted(path));
        }
        assertThat(output).doesNotContain("\tat ");
    }

    @Test
    void itShouldRefuseInvalidOriginsQuietly(CapturedOutput output) {
        for (boolean isPublic : new boolean[]{true, false}) {
            try (ConfigurableApplicationContext context = run(SimplestRelayApplication.class, "org.tbk.nostr.relay.public-access=" + isPublic)) {
                assertThatThrownBy(() -> new TestClient(uri(context, "/"), "https://a.example.org, https://b.example.org").close())
                        .hasStackTraceContaining("400");
            }
        }
        assertThat(output).doesNotContain("ERROR");
    }

    @Test
    void itShouldCheckItsSetupWithLazyInitialization(CapturedOutput output) {
        assertThatThrownBy(() -> run(SimplestRelayApplication.class, "spring.main.lazy-initialization=true", "org.tbk.nostr.store.enabled=false"));
        assertThat(output).contains("The nostr relay cannot start: It does not know where to keep events.");
        assertThatThrownBy(() -> run(SimplestRelayApplication.class, "spring.main.lazy-initialization=true",
                "org.tbk.nostr.nip62.enabled=true", "org.tbk.nostr.store.apply-vanish-requests=false"));
        assertThat(output).contains("requests to vanish are accepted, but the store does not apply them");
    }

    @Test
    void itShouldPassOnEventsWithLazyInitialization() {
        try (ConfigurableApplicationContext context = run(SimplestRelayApplication.class, "spring.main.lazy-initialization=true");
             TestClient client = new TestClient(uri(context, "/")).subscribe()) {
            Event event = MoreEvents.createFinalizedTextNote(SimpleSigner.random(), "GM");
            client.send(event);
            assertThat(List.of(client.next().getKindCase(), client.next().getKindCase()))
                    .containsExactlyInAnyOrder(Response.KindCase.OK, Response.KindCase.EVENT);
        }
    }
}
