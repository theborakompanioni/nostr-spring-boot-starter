package org.tbk.nostr.relay.plugin.ratelimit.config;

import lombok.Getter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;
import org.tbk.nostr.relay.plugin.ratelimit.RateLimit;

import javax.annotation.Nullable;
import java.util.Optional;

@ConfigurationProperties(prefix = "org.tbk.nostr.relay.plugin.rate-limit")
@Getter
public class RateLimitPluginProperties implements Validator {

    private final boolean enabled;

    /**
     * Events per IP address. Default: 30 per minute, burst 60.
     */
    private final Limit eventsPerIp;

    /**
     * Requests (REQ, COUNT, AUTH) per IP address. Default: 60 per minute, burst 200.
     */
    private final Limit requestsPerIp;

    /**
     * Events per logged-in pubkey. Not limited unless both values are set.
     */
    @Nullable
    private final Limit eventsPerPubkey;

    @ConstructorBinding
    public RateLimitPluginProperties(boolean enabled,
                                     @DefaultValue Limit eventsPerIp,
                                     @DefaultValue Limit requestsPerIp,
                                     @Nullable Limit eventsPerPubkey) {
        this.enabled = enabled;
        this.eventsPerIp = eventsPerIp.withDefaults(30, 60);
        this.requestsPerIp = requestsPerIp.withDefaults(60, 200);
        this.eventsPerPubkey = eventsPerPubkey;
    }

    @Getter
    public static class Limit {
        /**
         * Tokens that refill per minute.
         */
        @Nullable
        private final Integer perMinute;

        /**
         * Tokens a client may use at once.
         */
        @Nullable
        private final Integer burst;

        @ConstructorBinding
        public Limit(@Nullable Integer perMinute, @Nullable Integer burst) {
            this.perMinute = perMinute;
            this.burst = burst;
        }

        Limit withDefaults(int defaultPerMinute, int defaultBurst) {
            return new Limit(perMinute != null ? perMinute : defaultPerMinute, burst != null ? burst : defaultBurst);
        }

        RateLimit toRateLimit(String name) {
            return new RateLimit(name, perMinute, burst);
        }
    }

    RateLimit eventsPerIp() {
        return eventsPerIp.toRateLimit("events-per-ip");
    }

    RateLimit requestsPerIp() {
        return requestsPerIp.toRateLimit("requests-per-ip");
    }

    Optional<RateLimit> eventsPerPubkey() {
        return Optional.ofNullable(eventsPerPubkey).map(it -> it.toRateLimit("events-per-pubkey"));
    }

    @Override
    public boolean supports(Class<?> clazz) {
        return clazz == RateLimitPluginProperties.class;
    }

    @Override
    public void validate(Object target, Errors errors) {
        RateLimitPluginProperties properties = (RateLimitPluginProperties) target;

        validate("eventsPerIp", properties.eventsPerIp, errors);
        validate("requestsPerIp", properties.requestsPerIp, errors);
        if (properties.eventsPerPubkey != null) {
            validate("eventsPerPubkey", properties.eventsPerPubkey, errors);
        }
    }

    private static void validate(String field, Limit limit, Errors errors) {
        validateValue(field + ".perMinute", "per-minute", limit.perMinute, errors);
        validateValue(field + ".burst", "burst", limit.burst, errors);
    }

    private static void validateValue(String field, String name, @Nullable Integer value, Errors errors) {
        if (value == null) {
            errors.rejectValue(field, field + ".missing", name + " is missing");
        } else if (value < 1) {
            errors.rejectValue(field, field + ".invalid", name + " must be at least 1");
        }
    }
}
