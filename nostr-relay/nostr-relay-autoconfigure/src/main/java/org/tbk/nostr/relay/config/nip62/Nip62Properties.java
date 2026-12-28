package org.tbk.nostr.relay.config.nip62;

import lombok.AllArgsConstructor;
import lombok.Getter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;

@ConfigurationProperties(
        prefix = "org.tbk.nostr.nip62",
        ignoreUnknownFields = false
)
@Getter
@AllArgsConstructor(onConstructor = @__(@ConstructorBinding))
public class Nip62Properties {

    /**
     * Whether requests to vanish (kind 62) are accepted: they must be addressed to this relay (see
     * {@code org.tbk.nostr.relay.hosts}) or to all relays. Deleting is up to the storage. If not, they are refused.
     */
    private boolean enabled;
}
