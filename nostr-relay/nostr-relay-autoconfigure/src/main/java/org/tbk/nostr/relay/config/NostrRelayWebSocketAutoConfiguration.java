package org.tbk.nostr.relay.config;

import jakarta.servlet.ServletContext;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.BeanFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletPath;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.handler.AbstractUrlHandlerMapping;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.handler.LoggingWebSocketHandlerDecorator;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.web.socket.server.support.OriginHandshakeInterceptor;
import org.springframework.web.socket.server.support.WebSocketHttpRequestHandler;
import org.tbk.nostr.relay.NostrWebSocketHandlerDispatcher;

import java.util.ArrayList;
import java.util.List;

/**
 * Serves the relay to websocket clients, beside the pages and websockets of the application.
 */
@Slf4j
@AutoConfiguration(after = NostrRelayAutoConfiguration.class)
@ConditionalOnRelayEnabled
@ConditionalOnClass(WebSocketHandler.class)
@ConditionalOnBean(NostrRelayAutoConfiguration.class)
public class NostrRelayWebSocketAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(name = "nostrRelayWebSocketFilter")
    FilterRegistrationBean<?> nostrRelayWebSocketFilter(NostrRelayProperties relayProperties, Environment environment,
                                                        ObjectProvider<DispatcherServletPath> servlet, ServletContext servletContext, BeanFactory beanFactory) {
        List<HandshakeInterceptor> interceptors = new ArrayList<>();
        if (relayProperties.isPublicAccess()) {
            // else, other sites could use the login of their visitors
            interceptors.add(new OriginHandshakeInterceptor(List.of("*")));
        }
        interceptors.add(new ClientAddressInterceptor());
        if (relayProperties.getTrustedPort() != null) {
            interceptors.add(new TrustedPortInterceptor(relayProperties.getTrustedPort()));
        }
        String path = RelayPath.of(relayProperties, servlet);
        FilterRegistrationBean<RelayWebSocketFilter> registration = new FilterRegistrationBean<>(
                new RelayWebSocketFilter(path, () -> new LoggingWebSocketHandlerDecorator(new UnlimitedFramesDecorator(beanFactory.getBean(NostrWebSocketHandlerDispatcher.class))), interceptors));
        registration.setName("nostrRelayWebSocketFilter");
        registration.setOrder(RelayFilterOrder.of(relayProperties, environment));
        log.info("The nostr relay is served at '{}'{}.", servletContext.getContextPath() + path, relayProperties.isPublicAccess() ? "" : ", behind the security of the application");
        return registration;
    }

    /**
     * The relay would take the clients of a websocket of the application at the same path.
     */
    @Bean
    static SmartInitializingSingleton nostrRelayPathConflictCheck(NostrRelayProperties relayProperties,
                                                                  ObjectProvider<HandlerMapping> mappings) {
        return () -> {
            String path = relayProperties.getWebsocketPath();
            boolean taken = mappings.stream().anyMatch(it -> it instanceof AbstractUrlHandlerMapping mapping && hasWebSocket(mapping, path));
            if (taken) {
                throw new NostrRelaySetupException("The application has a websocket of its own at '%s', the path of the relay".formatted(path),
                        "Set 'org.tbk.nostr.relay.websocket-path' to another path");
            }
        };
    }

    private static boolean hasWebSocket(AbstractUrlHandlerMapping mapping, String path) {
        Object handler = "/".equals(path) ? mapping.getRootHandler() : mapping.getHandlerMap().get(path);
        return handler instanceof WebSocketHttpRequestHandler;
    }
}
