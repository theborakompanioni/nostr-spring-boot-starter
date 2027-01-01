package org.tbk.nostr.relay.config;

import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistration;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.LoggingWebSocketHandlerDecorator;
import org.springframework.web.socket.server.standard.ServletServerContainerFactoryBean;
import org.springframework.web.socket.server.support.HttpSessionHandshakeInterceptor;
import org.tbk.nostr.relay.NostrWebSocketHandlerDispatcher;

@EnableWebSocket
@ConditionalOnWebApplication
@ConditionalOnClass(WebSocketConfigurer.class)
@AutoConfiguration
@ConditionalOnRelayEnabled
@RequiredArgsConstructor
public class NostrRelayWebSocketAutoConfiguration implements WebSocketConfigurer {

    private static final int TEXT_MESSAGE_BUFFER_SIZE = 64 * 1024;

    @NonNull
    private final NostrRelayProperties relayProperties;

    @NonNull
    private final NostrWebSocketHandlerDispatcher nostrWebSocketHandlerDispatcher;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        WebSocketHandlerRegistration registration = registry
                .addHandler(new LoggingWebSocketHandlerDecorator(nostrWebSocketHandlerDispatcher), relayProperties.getWebsocketPath())
                .addInterceptors(new HttpSessionHandshakeInterceptor(), new ClientAddressInterceptor())
                .setAllowedOrigins("*");
        if (relayProperties.getTrustedPort() != null) {
            registration.addInterceptors(new TrustedPortInterceptor(relayProperties.getTrustedPort()));
        }
    }

    @Bean
    ServletServerContainerFactoryBean createWebSocketContainer() {
        ServletServerContainerFactoryBean container = new ServletServerContainerFactoryBean();
        // messages longer than the buffer are received in fragments (and assembled up to the max message length)
        container.setMaxTextMessageBufferSize(Math.min(relayProperties.getMaxMessageLength(), TEXT_MESSAGE_BUFFER_SIZE));
        container.setMaxBinaryMessageBufferSize(8192);
        return container;
    }
}
