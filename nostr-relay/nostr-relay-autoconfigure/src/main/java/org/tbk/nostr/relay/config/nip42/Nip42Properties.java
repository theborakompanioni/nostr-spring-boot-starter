package org.tbk.nostr.relay.config.nip42;

import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.List;

@ConfigurationProperties(
        prefix = "org.tbk.nostr.nip42",
        ignoreUnknownFields = false
)
@Getter
@AllArgsConstructor(onConstructor = @__(@ConstructorBinding))
public class Nip42Properties implements Validator {
    private static final Duration DEFAULT_MAX_CHALLENGE_TIMESTAMP_OFFSET_INTERVAL = Duration.ofMinutes(10);

    private boolean enabled;

    private Duration maxChallengeTimestampOffsetInterval;

    /**
     * The (public) hosts of this relay, compared with the host of the "relay" tag of auth events (e.g.
     * {@code relay.example.org}). Required: the host the client connected to (Host header) cannot be used instead, as it
     * is controlled by the client.
     */
    private List<String> relayHosts;

    public List<String> getRelayHosts() {
        return relayHosts == null ? List.of() : List.copyOf(relayHosts);
    }

    public Duration getMaxChallengeTimestampOffsetInterval() {
        return maxChallengeTimestampOffsetInterval != null ? maxChallengeTimestampOffsetInterval : DEFAULT_MAX_CHALLENGE_TIMESTAMP_OFFSET_INTERVAL;
    }

    private static boolean isHost(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        try {
            URI uri = new URI("wss://" + value);
            return value.equalsIgnoreCase(uri.getHost()) && uri.getPort() == -1 && uri.getRawPath().isEmpty()
                   && uri.getRawUserInfo() == null && uri.getRawQuery() == null && uri.getRawFragment() == null;
        } catch (URISyntaxException e) {
            return false;
        }
    }

    @Override
    public boolean supports(Class<?> clazz) {
        return clazz == Nip42Properties.class;
    }

    @Override
    public void validate(Object target, Errors errors) {
        Nip42Properties properties = (Nip42Properties) target;

        if (properties.isEnabled() && properties.getRelayHosts().isEmpty()) {
            String errorMessage = "'relayHosts' must not be empty: configure the public hosts of this relay";
            errors.rejectValue("relayHosts", "relayHosts.invalid", errorMessage);
        }

        for (String relayHost : properties.getRelayHosts()) {
            if (!isHost(relayHost)) {
                String errorMessage = "'relayHosts' must contain host names only (e.g. 'relay.example.org' - without scheme, port or path): '%s'".formatted(relayHost);
                errors.rejectValue("relayHosts", "relayHosts.invalid", errorMessage);
            }
        }

        if (properties.getMaxChallengeTimestampOffsetInterval().isNegative()) {
            String errorMessage = "'maxChallengeTimestampOffsetInterval' must be not be negative";
            errors.rejectValue("maxChallengeTimestampOffsetInterval", "maxChallengeTimestampOffsetInterval.invalid", errorMessage);
        }
    }
}
