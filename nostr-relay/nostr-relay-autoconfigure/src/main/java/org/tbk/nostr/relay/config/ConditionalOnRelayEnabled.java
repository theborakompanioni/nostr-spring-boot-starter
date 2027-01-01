package org.tbk.nostr.relay.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Matches servlet web applications with Spring MVC, unless {@code org.tbk.nostr.relay.enabled} is {@code false}.
 */
@Documented
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
// by name: in an annotation, a missing class is not handled
@ConditionalOnClass(name = "org.springframework.boot.webmvc.autoconfigure.DispatcherServletPath")
@ConditionalOnBooleanProperty(name = "org.tbk.nostr.relay.enabled", matchIfMissing = true)
public @interface ConditionalOnRelayEnabled {
}
