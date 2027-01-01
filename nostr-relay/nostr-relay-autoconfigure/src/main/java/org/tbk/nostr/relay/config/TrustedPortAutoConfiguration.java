package org.tbk.nostr.relay.config;

import org.apache.catalina.connector.Connector;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.jetty.servlet.JettyServletWebServerFactory;
import org.springframework.boot.tomcat.servlet.TomcatServletWebServerFactory;
import org.springframework.boot.web.server.WebServerFactoryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.tbk.nostr.relay.support.plugin.TrustedPort;

/**
 * With {@code org.tbk.nostr.relay.trusted-port}, the web server (Tomcat or Jetty) also listens on that port, on
 * {@value TrustedPort#ADDRESS} only. The main port stays the first one.
 */
@AutoConfiguration
@ConditionalOnRelayEnabled
@ConditionalOnClass(TrustedPort.class)
@ConditionalOnExpression("!'${org.tbk.nostr.relay.trusted-port:}'.isBlank()")
@EnableConfigurationProperties(NostrRelayProperties.class)
class TrustedPortAutoConfiguration {

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(TomcatServletWebServerFactory.class)
    static class TomcatConfiguration {

        @Bean
        WebServerFactoryCustomizer<TomcatServletWebServerFactory> nostrRelayTomcatTrustedPortCustomizer(NostrRelayProperties properties) {
            return factory -> {
                Connector connector = new Connector();
                connector.setPort(properties.getTrustedPort());
                connector.setProperty("address", TrustedPort.ADDRESS);
                factory.addAdditionalConnectors(connector);
            };
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(JettyServletWebServerFactory.class)
    static class JettyConfiguration {

        @Bean
        WebServerFactoryCustomizer<JettyServletWebServerFactory> nostrRelayJettyTrustedPortCustomizer(NostrRelayProperties properties) {
            return factory -> factory.addServerCustomizers((Server server) -> {
                ServerConnector connector = new ServerConnector(server);
                connector.setHost(TrustedPort.ADDRESS);
                connector.setPort(properties.getTrustedPort());
                server.addConnector(connector);
            });
        }
    }
}
