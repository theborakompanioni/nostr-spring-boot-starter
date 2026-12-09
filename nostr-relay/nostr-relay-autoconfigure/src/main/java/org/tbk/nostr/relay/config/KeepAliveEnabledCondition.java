package org.tbk.nostr.relay.config;

import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

import java.time.Duration;

/**
 * Matches unless {@code org.tbk.nostr.relay.ping-interval} is zero (pings and the idle timeout are enabled by default).
 */
class KeepAliveEnabledCondition extends SpringBootCondition {

    private static final String PROPERTY_NAME = "org.tbk.nostr.relay.ping-interval";

    @Override
    public ConditionOutcome getMatchOutcome(ConditionContext context, AnnotatedTypeMetadata metadata) {
        boolean disabled = Binder.get(context.getEnvironment())
                .bind(PROPERTY_NAME, Duration.class)
                .map(Duration::isZero)
                .orElse(false);
        return disabled
                ? ConditionOutcome.noMatch("'%s' is zero".formatted(PROPERTY_NAME))
                : ConditionOutcome.match("'%s' is not zero".formatted(PROPERTY_NAME));
    }
}
