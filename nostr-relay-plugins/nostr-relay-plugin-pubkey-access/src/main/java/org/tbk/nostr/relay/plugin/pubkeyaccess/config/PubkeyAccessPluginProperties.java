package org.tbk.nostr.relay.plugin.pubkeyaccess.config;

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
import java.util.List;

@ConfigurationProperties(prefix = "org.tbk.nostr.relay.plugin.pubkey-access")
@Getter
public class PubkeyAccessPluginProperties implements Validator {

    public enum Mode {
        /**
         * Only allowed keys may publish.
         */
        RESTRICTED,
        /**
         * Everyone but banned keys may publish.
         */
        OPEN
    }

    public enum Source {
        /**
         * The keys in {@code allowed} and {@code banned}.
         */
        PROPERTIES,
        /**
         * The table {@code nostr_relay_plugin_pubkey_access} of the application's datasource.
         */
        DATABASE
    }

    private final boolean enabled;

    /**
     * Who may publish.
     */
    private final Mode mode;

    /**
     * Where the allowed and banned keys are.
     */
    private final Source source;

    /**
     * Allowed keys (hex or npub), with source properties only.
     */
    private final List<String> allowed;

    /**
     * Banned keys (hex or npub), with source properties only.
     */
    private final List<String> banned;

    private final Database database;

    @ConstructorBinding
    public PubkeyAccessPluginProperties(boolean enabled,
                                        @DefaultValue("restricted") Mode mode,
                                        @DefaultValue("properties") Source source,
                                        @DefaultValue List<String> allowed,
                                        @DefaultValue List<String> banned,
                                        @DefaultValue Database database) {
        this.enabled = enabled;
        this.mode = mode;
        this.source = source;
        this.allowed = List.copyOf(allowed);
        this.banned = List.copyOf(banned);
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

    List<XonlyPublicKey> allowedKeys() {
        return allowed.stream().map(PubkeyAccessPluginProperties::parsePublicKey).toList();
    }

    List<XonlyPublicKey> bannedKeys() {
        return banned.stream().map(PubkeyAccessPluginProperties::parsePublicKey).toList();
    }

    @Override
    public boolean supports(Class<?> clazz) {
        return clazz == PubkeyAccessPluginProperties.class;
    }

    @Override
    public void validate(Object target, Errors errors) {
        PubkeyAccessPluginProperties properties = (PubkeyAccessPluginProperties) target;

        if (!properties.database.refreshInterval.isPositive()) {
            errors.rejectValue("database.refreshInterval", "refreshInterval.invalid", "refresh-interval must be positive");
        }
        validateKeys("allowed", properties.allowed, properties.source, errors);
        validateKeys("banned", properties.banned, properties.source, errors);
    }

    private static void validateKeys(String field, List<String> keys, Source source, Errors errors) {
        if (source == Source.DATABASE && !keys.isEmpty()) {
            errors.rejectValue(field, field + ".invalid", field + " must be empty with source database");
        }
        for (String key : keys) {
            try {
                if (!parsePublicKey(key).getPublicKey().isValid()) {
                    errors.rejectValue(field, field + ".invalid", "Value must be a valid public key");
                }
            } catch (RuntimeException e) {
                errors.rejectValue(field, field + ".invalid", "Error while parsing pubkey");
            }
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
