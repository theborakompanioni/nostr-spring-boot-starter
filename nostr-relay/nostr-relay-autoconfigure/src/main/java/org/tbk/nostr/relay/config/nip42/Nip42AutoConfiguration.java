package org.tbk.nostr.relay.config.nip42;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureBefore;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Lazy;
import org.springframework.core.annotation.Order;
import org.tbk.nostr.relay.config.ConditionalOnRelayEnabled;
import org.tbk.nostr.relay.config.NostrRelayAutoConfiguration;
import org.tbk.nostr.relay.config.NostrRelayProperties;
import org.tbk.nostr.relay.config.NostrRelaySetupException;
import org.tbk.nostr.relay.handler.AuthRequestHandler;
import org.tbk.nostr.relay.interceptor.AuthenticationChallenger;
import org.tbk.nostr.relay.interceptor.InterceptorOrder;
import org.tbk.nostr.relay.nip42.Nip42Support;
import org.tbk.nostr.relay.nip42.handler.AuthConnectionEstablishedHandler;
import org.tbk.nostr.relay.nip42.handler.SimpleAuthRequestHandler;
import org.tbk.nostr.relay.nip42.impl.SimpleAuthenticationChallenger;
import org.tbk.nostr.relay.nip42.impl.SimpleNip42Support;
import org.tbk.nostr.relay.nip42.interceptor.AuthenticationInterceptor;
import org.tbk.nostr.relay.nip42.interceptor.SimpleAuthenticationInterceptor;
import org.tbk.nostr.relay.nip42.validation.AuthEventValidator;

import java.time.Clock;

@AutoConfiguration
@Lazy(false)
@ConditionalOnRelayEnabled
@AutoConfigureBefore(NostrRelayAutoConfiguration.class)
@EnableConfigurationProperties({Nip42Properties.class, NostrRelayProperties.class})
@ConditionalOnClass(Nip42Support.class)
@ConditionalOnProperty(value = "org.tbk.nostr.nip42.enabled")
class Nip42AutoConfiguration {

    private final Nip42Properties properties;

    private final NostrRelayProperties relayProperties;

    // also with a custom AuthRequestHandler: the hosts of auth events must be compared with something
    Nip42AutoConfiguration(Nip42Properties properties, NostrRelayProperties relayProperties) {
        if (relayProperties.getHosts().isEmpty()) {
            throw new NostrRelaySetupException("'org.tbk.nostr.relay.hosts' must not be empty if NIP-42 is enabled",
                    "configure the public hosts of this relay");
        }
        this.properties = properties;
        this.relayProperties = relayProperties;
    }

    @Bean
    @ConditionalOnMissingBean(Nip42Support.class)
    Nip42Support nostrRelaySimpleNip42Support() {
        return new SimpleNip42Support();
    }

    @Bean
    @ConditionalOnMissingBean
    AuthConnectionEstablishedHandler nostrRelayAuthConnectionEstablishedHandler(Nip42Support nip42Support) {
        return new AuthConnectionEstablishedHandler(nip42Support);
    }

    @Bean
    @ConditionalOnMissingBean(AuthenticationChallenger.class)
    AuthenticationChallenger nostrRelayAuthenticationChallenger(Nip42Support nip42Support) {
        return new SimpleAuthenticationChallenger(nip42Support);
    }

    @Bean
    @ConditionalOnMissingBean
    AuthEventValidator nostrRelayAuthEventValidator() {
        return new AuthEventValidator();
    }

    @Bean
    @ConditionalOnMissingBean(AuthRequestHandler.class)
    AuthRequestHandler nostrRelaySimpleAuthRequestHandler(Nip42Support nip42Support, ApplicationEventPublisher eventPublisher) {
        return new SimpleAuthRequestHandler(
                nip42Support,
                eventPublisher,
                properties.getMaxChallengeTimestampOffsetInterval(),
                relayProperties.getHosts(),
                Clock.systemUTC()
        );
    }

    @Bean
    @Order(InterceptorOrder.AUTHENTICATION)
    @ConditionalOnMissingBean(AuthenticationInterceptor.class)
    AuthenticationInterceptor nostrRelaySimpleAuthenticationInterceptor(Nip42Support nip42Support, AuthenticationChallenger challenger) {
        return new SimpleAuthenticationInterceptor(nip42Support, challenger);
    }

}
