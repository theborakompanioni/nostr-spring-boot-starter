package org.tbk.nostr.relay.plugin.allowlist.config;

import fr.acinq.bitcoin.XonlyPublicKey;
import lombok.Getter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;
import org.tbk.nostr.nip19.Nip19;
import org.tbk.nostr.nip19.Nip19Type;
import org.tbk.nostr.nip19.Npub;
import org.tbk.nostr.util.MorePublicKeys;

import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

@ConfigurationProperties(
        prefix = "org.tbk.nostr.relay.plugin.allowlist",
        ignoreUnknownFields = true
)
@Getter
public class AllowlistPluginProperties implements Validator {

    public enum Source {
        /**
         * The keys in {@code allowed}.
         */
        PROPERTIES,
        /**
         * The table {@code nostr_relay_plugin_allowlist} of the application's datasource.
         */
        DATABASE
    }

    private final boolean enabled;

    private final Source source;

    private final List<String> allowed;

    private final Database database;

    @ConstructorBinding
    public AllowlistPluginProperties(boolean enabled,
                                     @DefaultValue("properties") Source source,
                                     List<String> allowed,
                                     @DefaultValue Database database) {
        this.enabled = enabled;
        this.source = source;
        this.allowed = allowed;
        this.database = database;
    }

    @Getter
    public static class Database {
        /**
         * Migrate the table on startup. If false, the table is neither created nor checked.
         */
        private final boolean initializeSchema;

        /**
         * How often the table is read again.
         */
        private final Duration refreshInterval;

        @ConstructorBinding
        public Database(@DefaultValue("true") boolean initializeSchema,
                        @DefaultValue("1m") Duration refreshInterval) {
            this.initializeSchema = initializeSchema;
            this.refreshInterval = refreshInterval;
        }
    }

    public List<XonlyPublicKey> getAllowed() {
        return allowed == null ? Collections.emptyList() : allowed.stream()
                .map(AllowlistPluginProperties::tryParsePublicKey)
                .filter(Optional::isPresent)
                .map(Optional::get)
                .filter(it -> it.getPublicKey().isValid())
                .toList();
    }

    @Override
    public boolean supports(Class<?> clazz) {
        return clazz == AllowlistPluginProperties.class;
    }

    @Override
    public void validate(Object target, Errors errors) {
        AllowlistPluginProperties properties = (AllowlistPluginProperties) target;

        if (properties.database != null && properties.database.refreshInterval != null
            && !properties.database.refreshInterval.isPositive()) {
            errors.rejectValue("database.refreshInterval", "refreshInterval.invalid", "refresh-interval must be positive");
        }
        if (properties.source == Source.DATABASE && properties.allowed != null && !properties.allowed.isEmpty()) {
            errors.rejectValue("allowed", "allowed.invalid", "allowed must be empty with source database");
        }

        if (properties.allowed != null) {
            properties.allowed.forEach(it -> {
                Optional<XonlyPublicKey> pubkeyOrEmpty = tryParsePublicKey(it);
                if (pubkeyOrEmpty.isEmpty()) {
                    errors.rejectValue("allowed", "allowed.invalid", "Error while parsing pubkey");
                } else {
                    if (!pubkeyOrEmpty.get().getPublicKey().isValid()) {
                        errors.rejectValue("allowed", "allowed.invalid", "Value must be a valid public key");
                    }
                }
            });
        }
    }

    private static Optional<XonlyPublicKey> tryParsePublicKey(String value) {
        try {
            return Optional.of(parsePublicKey(value));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    // parse pubkey from hex or npub
    private static XonlyPublicKey parsePublicKey(String value) {
        return Nip19.tryDecode(value)
                .filter(it -> it.getEntityType() == Nip19Type.NPUB)
                .map(Npub.class::cast)
                .map(Npub::getPublicKey)
                .orElseGet(() -> MorePublicKeys.fromHex(value));
    }
}
