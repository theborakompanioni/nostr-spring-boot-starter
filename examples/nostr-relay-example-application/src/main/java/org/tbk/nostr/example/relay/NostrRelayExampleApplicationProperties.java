package org.tbk.nostr.example.relay;

import fr.acinq.bitcoin.MnemonicCode;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.validation.Errors;
import org.springframework.validation.ValidationUtils;
import org.springframework.validation.Validator;

import javax.annotation.Nullable;
import java.time.Duration;
import java.util.Optional;

@ConfigurationProperties(
        prefix = "org.tbk.nostr.example.relay",
        ignoreUnknownFields = false
)
@Getter
@AllArgsConstructor(onConstructor = @__(@ConstructorBinding))
public class NostrRelayExampleApplicationProperties implements Validator {

    private static final int INITIAL_QUERY_LIMIT_DEFAULT = 100;

    private static final AsyncExecutorProperties DEFAULT_ASYNC_EXECUTOR = new AsyncExecutorProperties();

    private static final PurgeProperties DEFAULT_PURGE = new PurgeProperties();

    @Nullable
    private IdentityProperties identity;

    @Nullable
    private Boolean startupEventsEnabled;

    // initial message sent to users on websocket connection established
    @Nullable
    private String greeting;

    @Nullable
    private Integer initialQueryLimit;

    @Nullable
    private AsyncExecutorProperties asyncExecutor;

    @Nullable
    private PurgeProperties purge;

    public Optional<IdentityProperties> getIdentity() {
        return Optional.ofNullable(identity);
    }

    public Optional<Boolean> getStartupEventsEnabled() {
        return Optional.ofNullable(startupEventsEnabled);
    }

    public Optional<String> getGreeting() {
        return Optional.ofNullable(greeting).filter(it -> !it.isBlank());
    }

    public int getInitialQueryLimit() {
        return Optional.ofNullable(initialQueryLimit).orElse(INITIAL_QUERY_LIMIT_DEFAULT);
    }


    public AsyncExecutorProperties getAsyncExecutor() {
        return Optional.ofNullable(asyncExecutor).orElse(DEFAULT_ASYNC_EXECUTOR);
    }

    public PurgeProperties getPurge() {
        return Optional.ofNullable(purge).orElse(DEFAULT_PURGE);
    }

    public boolean isStartupEventsEnabled() {
        return getStartupEventsEnabled().orElse(true);
    }

    @Override
    public boolean supports(Class<?> clazz) {
        return clazz == NostrRelayExampleApplicationProperties.class;
    }

    @Override
    public void validate(Object target, Errors errors) {
        NostrRelayExampleApplicationProperties properties = (NostrRelayExampleApplicationProperties) target;

        if (properties.isStartupEventsEnabled() && properties.getIdentity().isEmpty()) {
            String errorMessage = "'startupEventsEnabled' cannot be used if 'identity' is empty";
            errors.rejectValue("startupEventsEnabled", "startupEventsEnabled.invalid", errorMessage);
        }
        if (properties.getInitialQueryLimit() <= 0) {
            String errorMessage = "'initialQueryLimit' must be greater than zero";
            errors.rejectValue("initialQueryLimit", "initialQueryLimit.invalid", errorMessage);
        }

        errors.pushNestedPath("purge");
        ValidationUtils.invokeValidator(properties.getPurge(), properties.getPurge(), errors);
        errors.popNestedPath();

        properties.getIdentity().ifPresent(it -> {
            errors.pushNestedPath("identity");
            ValidationUtils.invokeValidator(it, it, errors);
            errors.popNestedPath();
        });
    }

    @Getter
    @AllArgsConstructor(onConstructor = @__(@ConstructorBinding))
    public static class IdentityProperties implements Validator {

        private String mnemonics;

        @Nullable
        private String passphrase;

        public byte[] getSeed() {
            return MnemonicCode.toSeed(getMnemonics(), getPassphrase().orElse(""));
        }

        public Optional<String> getPassphrase() {
            return Optional.ofNullable(passphrase);
        }

        @Override
        public boolean supports(Class<?> clazz) {
            return clazz == IdentityProperties.class;
        }

        @Override
        public void validate(Object target, Errors errors) {
            IdentityProperties properties = (IdentityProperties) target;

            String mnemonics = properties.getMnemonics();
            try {
                MnemonicCode.validate(mnemonics);
            } catch (Exception e) {
                String errorMessage = "'mnemonics' must be a valid mnemonic phrase";
                errors.rejectValue("mnemonics", "mnemonics.invalid", errorMessage);
            }
        }
    }

    @Getter
    @NoArgsConstructor
    @AllArgsConstructor(onConstructor = @__(@ConstructorBinding))
    public static class AsyncExecutorProperties implements Validator {

        private static final int MAX_POOL_SIZE_DEFAULT = 1;

        private static final int QUEUE_CAPACITY_DEFAULT = 10_000;

        private Integer maxPoolSize;

        // tasks submitted while the queue is full are run by the submitting thread (back pressure)
        private Integer queueCapacity;

        public int getMaxPoolSize() {
            return Optional.ofNullable(maxPoolSize).orElse(MAX_POOL_SIZE_DEFAULT);
        }

        public int getQueueCapacity() {
            return Optional.ofNullable(queueCapacity).orElse(QUEUE_CAPACITY_DEFAULT);
        }

        @Override
        public boolean supports(Class<?> clazz) {
            return clazz == AsyncExecutorProperties.class;
        }

        @Override
        public void validate(Object target, Errors errors) {
            AsyncExecutorProperties properties = (AsyncExecutorProperties) target;

            if (properties.getMaxPoolSize() <= 0) {
                String errorMessage = "'maxPoolSize' must be greater than zero";
                errors.rejectValue("maxPoolSize", "maxPoolSize.invalid", errorMessage);
            }
            if (properties.getQueueCapacity() <= 0) {
                String errorMessage = "'queueCapacity' must be greater than zero";
                errors.rejectValue("queueCapacity", "queueCapacity.invalid", errorMessage);
            }
        }
    }

    /**
     * Deleted and expired events are not served, but kept in the database (marked as deleted/expired). If enabled,
     * their content, tags and full-text search info are periodically removed after the given retention period
     * (a small tombstone of each event is kept, so that the same events are not accepted again).
     */
    @Getter
    @NoArgsConstructor
    @AllArgsConstructor(onConstructor = @__(@ConstructorBinding))
    public static class PurgeProperties implements Validator {

        private static final Duration INTERVAL_DEFAULT = Duration.ofHours(1);

        private static final Duration RETENTION_DEFAULT = Duration.ofDays(1);

        private static final int BATCH_SIZE_DEFAULT = 1_000;

        @Nullable
        private Boolean enabled;

        @Nullable
        private Duration interval;

        @Nullable
        private Duration retention;

        @Nullable
        private Integer batchSize;

        public boolean isEnabled() {
            return Optional.ofNullable(enabled).orElse(true);
        }

        public Duration getInterval() {
            return Optional.ofNullable(interval).orElse(INTERVAL_DEFAULT);
        }

        public Duration getRetention() {
            return Optional.ofNullable(retention).orElse(RETENTION_DEFAULT);
        }

        public int getBatchSize() {
            return Optional.ofNullable(batchSize).orElse(BATCH_SIZE_DEFAULT);
        }

        @Override
        public boolean supports(Class<?> clazz) {
            return clazz == PurgeProperties.class;
        }

        @Override
        public void validate(Object target, Errors errors) {
            PurgeProperties properties = (PurgeProperties) target;

            if (!properties.getInterval().isPositive()) {
                errors.rejectValue("interval", "interval.invalid", "'interval' must be positive");
            }
            if (properties.getRetention().isNegative()) {
                errors.rejectValue("retention", "retention.invalid", "'retention' must not be negative");
            }
            if (properties.getBatchSize() <= 0) {
                errors.rejectValue("batchSize", "batchSize.invalid", "'batchSize' must be greater than zero");
            }
        }
    }
}
