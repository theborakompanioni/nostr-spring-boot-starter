package org.tbk.nostr.relay.config.nip11;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletPath;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.tbk.nostr.nip11.RelayInfoDocument;
import org.tbk.nostr.relay.config.NostrRelayProperties;
import org.tbk.nostr.relay.nip11.RelayInfoWriterFilter;
import org.tbk.nostr.relay.plugin.RelayInfo;
import org.tbk.nostr.relay.plugin.RelayInfoContributor;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

class Nip11AutoConfigurationTest {

    private final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withUserConfiguration(RelayPropertiesConfig.class)
            .withConfiguration(AutoConfigurations.of(Nip11AutoConfiguration.class))
            .withPropertyValues("org.tbk.nostr.nip11.enabled=true", "org.tbk.nostr.nip11.relay-info.name=test");

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(NostrRelayProperties.class)
    static class RelayPropertiesConfig {
    }

    @Configuration(proxyBeanMethods = false)
    static class RestrictedWritesConfig {
        @Bean
        RelayInfoDocumentCustomizer restrictedWrites() {
            return (document, limitation) -> limitation.restrictedWrites(true);
        }
    }

    private static String relayInfo(RelayInfoWriterFilter filter) throws Exception {
        return relayInfo(filter, "", "/");
    }

    private static String relayInfo(RelayInfoWriterFilter filter, String contextPath, String requestUri) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", requestUri);
        request.setContextPath(contextPath);
        request.addHeader("Accept", "application/nostr+json");
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request, response, new MockFilterChain());
        return response.getContentAsString();
    }

    @Test
    void itShouldApplyCustomizers() {
        runner.withUserConfiguration(RestrictedWritesConfig.class).run(context ->
                assertThat(relayInfo(context.getBean(RelayInfoWriterFilter.class)), containsString("\"restricted_writes\":true")));
    }

    @Test
    void itShouldOmitRestrictedWritesWithoutCustomizer() {
        runner.run(context ->
                assertThat(relayInfo(context.getBean(RelayInfoWriterFilter.class)), not(containsString("restricted_writes"))));
    }

    @Test
    void itShouldAddWhatPluginsContribute() {
        runner.withPropertyValues("org.tbk.nostr.nip11.relay-info.supported-nips=1,11")
                .withBean(RelayInfoContributor.class, () -> info -> {
                    info.supportedNip(43);
                    info.supportedNip(11);
                    info.restrictedWrites();
                })
                .run(context -> {
                    RelayInfoDocument document = RelayInfoDocument.fromJson(relayInfo(context.getBean(RelayInfoWriterFilter.class)));
                    assertThat(document.getSupportedNips(), contains(1, 11, 43));
                    assertThat(document.getLimitation().getRestrictedWrites(), is(true));
                });
    }

    @Test
    void itShouldApplyCustomizersAfterContributors() {
        runner.withBean(RelayInfoContributor.class, () -> RelayInfo::restrictedWrites)
                .withBean(RelayInfoDocumentCustomizer.class, () -> (document, limitation) -> limitation.restrictedWrites(false))
                .run(context -> assertThat(relayInfo(context.getBean(RelayInfoWriterFilter.class)), containsString("\"restricted_writes\":false")));
    }

    @Test
    void itShouldServeTheDocumentBelowAContextPath() {
        runner.run(context -> {
            RelayInfoWriterFilter filter = context.getBean(RelayInfoWriterFilter.class);
            assertThat(relayInfo(filter, "/relay", "/relay/"), containsString("\"name\":\"test\""));
            assertThat(relayInfo(filter, "/relay", "/relay/other"), is(emptyString()));
        });
        runner.withPropertyValues("org.tbk.nostr.relay.websocket-path=/relay").run(context -> {
            RelayInfoWriterFilter filter = context.getBean(RelayInfoWriterFilter.class);
            assertThat(relayInfo(filter, "/relay", "/relay/relay"), containsString("\"name\":\"test\""));
        });
    }

    @Test
    void itShouldStartWithoutRelayInfo() {
        new WebApplicationContextRunner()
                .withUserConfiguration(RelayPropertiesConfig.class)
                .withConfiguration(AutoConfigurations.of(Nip11AutoConfiguration.class))
                .withPropertyValues("org.tbk.nostr.nip11.enabled=true")
                .run(context -> assertThat(relayInfo(context.getBean(RelayInfoWriterFilter.class)), containsString("\"limitation\"")));
    }

    @Test
    void itShouldStayOutOfApplicationsWithoutSpringMvc() {
        runner.withClassLoader(new FilteredClassLoader(DispatcherServletPath.class))
                .run(context -> assertThat(context.getBeansOfType(RelayInfoWriterFilter.class), is(anEmptyMap())));
    }
}
