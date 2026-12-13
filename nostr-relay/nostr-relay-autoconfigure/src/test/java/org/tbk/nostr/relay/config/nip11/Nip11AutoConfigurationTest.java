package org.tbk.nostr.relay.config.nip11;

import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.tbk.nostr.relay.config.NostrRelayProperties;
import org.tbk.nostr.relay.nip11.RelayInfoWriterFilter;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;

class Nip11AutoConfigurationTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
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
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/");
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
    void itShouldStartWithoutRelayInfo() {
        new ApplicationContextRunner()
                .withUserConfiguration(RelayPropertiesConfig.class)
                .withConfiguration(AutoConfigurations.of(Nip11AutoConfiguration.class))
                .withPropertyValues("org.tbk.nostr.nip11.enabled=true")
                .run(context -> assertThat(relayInfo(context.getBean(RelayInfoWriterFilter.class)), containsString("\"limitation\"")));
    }
}
