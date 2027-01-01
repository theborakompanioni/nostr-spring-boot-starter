package org.tbk.nostr.relay.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.AnyNestedCondition;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Lazy;

/**
 * Says why there is no relay in a web application without Spring MVC.
 */
@Slf4j
@AutoConfiguration
@ConditionalOnBooleanProperty(name = "org.tbk.nostr.relay.enabled", matchIfMissing = true)
@Conditional(NostrRelayUnsupportedWebApplicationAutoConfiguration.WithoutSpringMvc.class)
class NostrRelayUnsupportedWebApplicationAutoConfiguration {

    @Bean
    @Lazy(false)
    static InitializingBean nostrRelayUnsupportedWebApplicationWarning() {
        return () -> log.warn("There is no nostr relay: it needs a servlet web application with Spring MVC ('spring-boot-starter-webmvc'). "
                              + "Set 'org.tbk.nostr.relay.enabled' to false if that is fine.");
    }

    static class WithoutSpringMvc extends AnyNestedCondition {
        WithoutSpringMvc() {
            super(ConfigurationPhase.PARSE_CONFIGURATION);
        }

        @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
        static class Reactive {
        }

        @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
        @ConditionalOnMissingClass("org.springframework.boot.webmvc.autoconfigure.DispatcherServletPath")
        static class OtherServlets {
        }
    }
}
