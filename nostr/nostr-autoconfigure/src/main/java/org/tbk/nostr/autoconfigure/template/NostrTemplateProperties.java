package org.tbk.nostr.autoconfigure.template;

import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.validation.Errors;
import org.springframework.validation.Validator;
import org.tbk.nostr.base.RelayUri;

@ConfigurationProperties(
        prefix = "org.tbk.nostr.template",
        ignoreUnknownFields = false
)
@Getter
@AllArgsConstructor(onConstructor = @__(@ConstructorBinding))
public class NostrTemplateProperties implements Validator {

    /**
     * The websocket uri of the relay the template connects to, e.g. "wss://relay.example.org".
     */
    private String relayUri;

    @Override
    public boolean supports(Class<?> clazz) {
        return clazz == NostrTemplateProperties.class;
    }

    @Override
    public void validate(Object target, Errors errors) {
        NostrTemplateProperties properties = (NostrTemplateProperties) target;

        if (properties.relayUri == null || properties.relayUri.isBlank()) {
            errors.rejectValue("relayUri", "relayUri.invalid", "'relayUri' must not be empty");
        } else if (!RelayUri.isValidRelayUriString(properties.relayUri)) {
            errors.rejectValue("relayUri", "relayUri.invalid",
                    "'relayUri' must be a valid uri with scheme 'ws' or 'wss'");
        }
    }
}
