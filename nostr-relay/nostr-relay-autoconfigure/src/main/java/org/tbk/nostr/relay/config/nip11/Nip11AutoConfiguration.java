package org.tbk.nostr.relay.config.nip11;

import lombok.NonNull;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureAfter;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletPath;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.tbk.nostr.relay.config.ConditionalOnRelayEnabled;
import org.tbk.nostr.nip11.RelayInfoDocument;
import org.tbk.nostr.relay.config.NostrRelayAutoConfiguration;
import org.tbk.nostr.relay.config.NostrRelayProperties;
import org.tbk.nostr.relay.config.RelayFilterOrder;
import org.tbk.nostr.relay.config.RelayPath;
import org.tbk.nostr.relay.nip11.RelayInfoWriterFilter;
import org.tbk.nostr.relay.plugin.RelayInfo;
import org.tbk.nostr.relay.plugin.RelayInfoContributor;
import org.tbk.nostr.relay.request.NostrRequestReader;

import java.util.LinkedHashSet;
import java.util.Set;

@AutoConfiguration
@ConditionalOnRelayEnabled
@AutoConfigureAfter(NostrRelayAutoConfiguration.class)
@EnableConfigurationProperties(Nip11Properties.class)
@ConditionalOnClass(RelayInfoWriterFilter.class)
@ConditionalOnProperty(value = "org.tbk.nostr.nip11.enabled")
@ConditionalOnBean(NostrRelayProperties.class)
@RequiredArgsConstructor
class Nip11AutoConfiguration {

    @NonNull
    private final NostrRelayProperties relayProperties;

    @NonNull
    private final Nip11Properties properties;

    @Bean
    @ConditionalOnMissingBean
    RelayInfoWriterFilter nostrRelayRelayInfoWriterFilter(ObjectProvider<RelayInfoContributor> contributors,
                                                ObjectProvider<RelayInfoDocumentCustomizer> customizers,
                                                ObjectProvider<DispatcherServletPath> servlet) {
        RelayInfoDocument.Builder document = properties.getRelayInfo().toRelayInfoDocument();
        RelayInfoDocument.Limitation.Builder limitation = RelayInfoDocument.Limitation.newBuilder()
                .maxLimit(relayProperties.getMaxLimitPerFilter())
                .defaultLimit(relayProperties.getDefaultLimit())
                .maxSubidLength(NostrRequestReader.MAX_SUBSCRIPTION_ID_LENGTH)
                // characters, not bytes: a message of n bytes never has more than n characters, i.e. clients
                // respecting the advertised length are never refused
                .maxMessageLength(relayProperties.getMaxMessageLength());
        contribute(contributors, document, limitation);
        // applications have the last word
        customizers.orderedStream().forEach(it -> it.customize(document, limitation));
        return new RelayInfoWriterFilter(RelayPath.of(relayProperties, servlet), document.limitation(limitation.build()).build());
    }

    @Bean
    FilterRegistrationBean<RelayInfoWriterFilter> nostrRelayInfoWriterFilterRegistration(RelayInfoWriterFilter filter, Environment environment) {
        FilterRegistrationBean<RelayInfoWriterFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(RelayFilterOrder.of(relayProperties, environment));
        return registration;
    }

    private void contribute(ObjectProvider<RelayInfoContributor> contributors,
                            RelayInfoDocument.Builder document,
                            RelayInfoDocument.Limitation.Builder limitation) {
        Set<Integer> supportedNips = new LinkedHashSet<>(properties.getRelayInfo().getSupportedNips());
        RelayInfo relayInfo = new RelayInfo() {
            @Override
            public void supportedNip(int nip) {
                supportedNips.add(nip);
            }

            @Override
            public void restrictedWrites() {
                limitation.restrictedWrites(true);
            }
        };
        contributors.orderedStream().forEach(it -> it.contribute(relayInfo));
        document.clearSupportedNips().supportedNips(supportedNips);
    }
}
