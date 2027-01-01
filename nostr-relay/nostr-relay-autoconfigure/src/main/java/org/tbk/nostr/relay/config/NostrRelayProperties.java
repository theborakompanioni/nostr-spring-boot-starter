package org.tbk.nostr.relay.config;

import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

import javax.annotation.Nullable;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

@ConfigurationProperties(
        prefix = "org.tbk.nostr.relay",
        ignoreUnknownFields = false
)
@Getter
@AllArgsConstructor(onConstructor = @__(@ConstructorBinding))
public class NostrRelayProperties implements Validator {
    private static final String DEFAULT_WEBSOCKET_PATH = "/";

    private static final int MAX_LIMIT_PER_FILTER_DEFAULT = 1_000;

    private static final int DEFAULT_LIMIT_DEFAULT = 100;

    private static final int MAX_FILTER_COUNT_DEFAULT = 21;

    private static final int MAX_MESSAGE_LENGTH_DEFAULT = 512 * 1024;

    private static final Duration PING_INTERVAL_DEFAULT = Duration.ofSeconds(30);

    private static final Duration IDLE_TIMEOUT_DEFAULT = Duration.ofSeconds(60);

    /**
     * The path of the relay, e.g. {@code /relay} (default: {@code /}). Only websocket clients (and NIP-11) are served
     * there: pages of the application at the same path still work.
     */
    @Nullable
    private String websocketPath;

    /**
     * The maximum {@code limit} of a filter: higher limits are clamped to this value (NIP-11 {@code max_limit}).
     */
    @Nullable
    private Integer maxLimitPerFilter;

    /**
     * The {@code limit} of filters without a limit (NIP-11 {@code default_limit}).
     */
    @Nullable
    private Integer defaultLimit;

    @Nullable
    private Integer maxFilterCount;

    @Nullable
    private Long createdAtLowerLimit;

    @Nullable
    private Long createdAtUpperLimit;

    /**
     * The maximum length (in characters) of messages from clients (NIP-11 {@code max_message_length}): longer messages
     * are refused (with {@code OK}, {@code CLOSED} or {@code NOTICE}).
     */
    @Nullable
    private Integer maxMessageLength;

    /**
     * The duration a session must be idle (nothing received from the client) before it is sent a ping, e.g. so that
     * proxies do not close idle connections. Zero disables pings and the idle timeout.
     */
    @Nullable
    private Duration pingInterval;

    /**
     * The duration a session must be idle (nothing received from the client, including pongs) before it is closed.
     * Must be greater than {@code ping-interval}.
     */
    @Nullable
    private Duration idleTimeout;

    /**
     * The (public) host names of this relay (e.g. {@code relay.example.org}), without scheme, port or path. Events
     * naming a relay are compared with them by host only. They cannot be taken from the host the client connected
     * to (Host header), as it is controlled by the client.
     */
    @Nullable
    private List<String> hosts;

    /**
     * Reserved for relay plugins ({@code org.tbk.nostr.relay.plugin.<name>}), which bind their own properties.
     */
    @Nullable
    private Map<String, String> plugin;

    /**
     * A port (1 to 65535) on which the web server also listens, on the loopback address only, for the tools of the
     * operator (Tomcat and Jetty). Plugins can tell clients on it from all others, e.g. to not limit them. Off if empty.
     */
    // optional: an empty value would fail as unbound
    @Nullable
    private Optional<Integer> trustedPort;

    /**
     * Whether the application is a relay (default: true).
     */
    @Nullable
    private Boolean enabled;

    /**
     * Whether everyone can connect to the relay, whatever the security rules of the application (default: true). If
     * not, the rules of the application apply to the path of the relay.
     */
    @Nullable
    private Boolean publicAccess;

    public boolean isEnabled() {
        return enabled == null || enabled;
    }

    public boolean isPublicAccess() {
        return publicAccess == null || publicAccess;
    }

    @Nullable
    public Integer getTrustedPort() {
        return trustedPort == null ? null : trustedPort.orElse(null);
    }

    public List<String> getHosts() {
        return hosts == null ? List.of() : List.copyOf(hosts);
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

    /**
     * No wildcards, and nothing that is encoded or normalized in requests.
     */
    private static boolean isPlainPath(String path) {
        return path.chars().noneMatch(it -> "*{}?#;%\\".indexOf(it) >= 0 || Character.isWhitespace(it))
               && !path.contains("//")
               && Stream.of(path.split("/")).noneMatch(it -> it.equals(".") || it.equals(".."));
    }

    public String getWebsocketPath() {
        return Optional.ofNullable(websocketPath)
                .filter(it -> !it.isBlank())
                .map(it -> it.startsWith("/") ? it : "/" + it)
                .orElse(DEFAULT_WEBSOCKET_PATH);
    }

    public int getMaxLimitPerFilter() {
        return Optional.ofNullable(maxLimitPerFilter).orElse(MAX_LIMIT_PER_FILTER_DEFAULT);
    }

    public int getDefaultLimit() {
        return Optional.ofNullable(defaultLimit).orElse(Math.min(DEFAULT_LIMIT_DEFAULT, getMaxLimitPerFilter()));
    }

    public int getMaxFilterCount() {
        return Optional.ofNullable(maxFilterCount).orElse(MAX_FILTER_COUNT_DEFAULT);
    }

    public int getMaxMessageLength() {
        return Optional.ofNullable(maxMessageLength).orElse(MAX_MESSAGE_LENGTH_DEFAULT);
    }

    public Duration getPingInterval() {
        return Optional.ofNullable(pingInterval).orElse(PING_INTERVAL_DEFAULT);
    }

    public Duration getIdleTimeout() {
        return Optional.ofNullable(idleTimeout).orElse(IDLE_TIMEOUT_DEFAULT);
    }

    public boolean isKeepAliveEnabled() {
        return !getPingInterval().isZero();
    }

    @Override
    public boolean supports(Class<?> clazz) {
        return clazz == NostrRelayProperties.class;
    }

    @Override
    public void validate(Object target, Errors errors) {
        NostrRelayProperties properties = (NostrRelayProperties) target;

        if (!isPlainPath(properties.getWebsocketPath())) {
            String errorMessage = "'websocketPath' must be a plain path, e.g. '/relay' (without wildcards, spaces, '?', '#', ';', '%%', '\\', '//', '.' or '..'): '%s'".formatted(properties.getWebsocketPath());
            errors.rejectValue("websocketPath", "websocketPath.invalid", errorMessage);
        }
        if (properties.getMaxLimitPerFilter() <= 0) {
            String errorMessage = "'maxLimitPerFilter' must be greater than zero";
            errors.rejectValue("maxLimitPerFilter", "maxLimitPerFilter.invalid", errorMessage);
        }
        if (properties.getDefaultLimit() <= 0) {
            String errorMessage = "'defaultLimit' must be greater than zero";
            errors.rejectValue("defaultLimit", "defaultLimit.invalid", errorMessage);
        } else if (properties.getDefaultLimit() > properties.getMaxLimitPerFilter()) {
            String errorMessage = "'defaultLimit' must be less than or equal to 'maxLimitPerFilter'";
            errors.rejectValue("defaultLimit", "defaultLimit.invalid", errorMessage);
        }
        if (properties.getMaxFilterCount() <= 0) {
            String errorMessage = "'maxFilterCount' must be greater than zero";
            errors.rejectValue("maxFilterCount", "maxFilterCount.invalid", errorMessage);
        }
        if (properties.getMaxMessageLength() <= 0) {
            String errorMessage = "'maxMessageLength' must be greater than zero";
            errors.rejectValue("maxMessageLength", "maxMessageLength.invalid", errorMessage);
        }
        if (properties.getPingInterval().isNegative()) {
            String errorMessage = "'pingInterval' must be greater than or equal to zero";
            errors.rejectValue("pingInterval", "pingInterval.invalid", errorMessage);
        } else if (properties.isKeepAliveEnabled() && properties.getIdleTimeout().compareTo(properties.getPingInterval()) <= 0) {
            String errorMessage = "'idleTimeout' must be greater than 'pingInterval'";
            errors.rejectValue("idleTimeout", "idleTimeout.invalid", errorMessage);
        }
        for (String host : properties.getHosts()) {
            if (!isHost(host)) {
                String errorMessage = "'hosts' must contain host names only (e.g. 'relay.example.org' - without scheme, port or path): '%s'".formatted(host);
                errors.rejectValue("hosts", "hosts.invalid", errorMessage);
            }
        }
        if (properties.getTrustedPort() != null && (properties.getTrustedPort() < 1 || properties.getTrustedPort() > 65535)) {
            String errorMessage = "'trustedPort' must be between 1 and 65535";
            errors.rejectValue("trustedPort", "trustedPort.invalid", errorMessage);
        }
        if (properties.getCreatedAtLowerLimit() != null) {
            if (properties.getCreatedAtLowerLimit() < 0) {
                String errorMessage = "'createdAtLowerLimit' must be greater than or equal to zero";
                errors.rejectValue("createdAtLowerLimit", "createdAtLowerLimit.invalid", errorMessage);
            }
        }
        if (properties.getCreatedAtLowerLimit() != null && properties.getCreatedAtUpperLimit() != null) {
            if (properties.getCreatedAtLowerLimit() > properties.getCreatedAtUpperLimit()) {
                String errorMessage = "'createdAtUpperLimit' must be greater than or equal to 'createdAtLowerLimit'";
                errors.rejectValue("createdAtUpperLimit", "createdAtUpperLimit.invalid", errorMessage);
            }
        }
    }
}
