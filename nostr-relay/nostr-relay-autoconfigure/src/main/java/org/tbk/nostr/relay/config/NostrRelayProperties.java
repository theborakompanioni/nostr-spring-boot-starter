package org.tbk.nostr.relay.config;

import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;

import javax.annotation.Nullable;
import java.util.Optional;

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

    public String getWebsocketPath() {
        return Optional.ofNullable(websocketPath)
                .filter(it -> !it.isBlank())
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

    @Override
    public boolean supports(Class<?> clazz) {
        return clazz == NostrRelayProperties.class;
    }

    @Override
    public void validate(Object target, Errors errors) {
        NostrRelayProperties properties = (NostrRelayProperties) target;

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
        if (properties.getCreatedAtLowerLimit() != null) {
            if (properties.getCreatedAtLowerLimit() < 0) {
                String errorMessage = "'createdAtLowerLimit' must be greater than or equal to zero";
                errors.rejectValue("createdAtLowerLimit", "createdAtLowerLimit.invalid", errorMessage);
            }
        }
        if (properties.getCreatedAtLowerLimit() != null && properties.getCreatedAtUpperLimit() != null) {
            if (properties.getCreatedAtLowerLimit() > properties.getCreatedAtUpperLimit()) {
                String errorMessage = "'createdAtLowerLimit' must be greater than or equal to 'createdAtLowerLimit'";
                errors.rejectValue("createdAtUpperLimit", "createdAtUpperLimit.invalid", errorMessage);
            }
        }
    }
}
