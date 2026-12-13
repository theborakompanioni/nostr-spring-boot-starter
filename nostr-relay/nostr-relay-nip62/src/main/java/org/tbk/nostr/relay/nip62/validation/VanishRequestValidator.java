package org.tbk.nostr.relay.nip62.validation;

import org.springframework.validation.Errors;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.TagValue;
import org.tbk.nostr.relay.validation.EventValidator;

import java.util.Collection;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Accepts requests to vanish (NIP-62, kind 62) addressed to this relay only.
 *
 * <p>A request is addressed to this relay if one of its {@code relay} tags is {@code ALL_RELAYS} or names one of
 * the relay's hosts. Scheme, port and path of the tag are not compared. {@code relay} tags that are neither are
 * ignored.
 *
 * <p>Without hosts, every request with a {@code relay} tag is accepted: also those addressed to other relays.
 */
public class VanishRequestValidator implements EventValidator {
    public static final int KIND = 62;

    private static final String TAG_NAME = "relay";
    private static final String ALL_RELAYS = "ALL_RELAYS";

    private final Set<String> relayHosts;

    /**
     * @param relayHosts the (public) hosts of this relay, may be empty
     */
    public VanishRequestValidator(Collection<String> relayHosts) {
        this.relayHosts = relayHosts.stream()
                .map(VanishRequestValidator::normalize)
                .collect(Collectors.toUnmodifiableSet());
    }

    // lowercase, without the trailing dot of a fully qualified name
    private static String normalize(String host) {
        String lowercase = host.toLowerCase(Locale.ROOT);
        return lowercase.endsWith(".") ? lowercase.substring(0, lowercase.length() - 1) : lowercase;
    }

    @Override
    public void validateEvent(Event event, Errors errors) {
        if (event.getKind() != KIND) {
            return;
        }

        boolean addressed = false;
        boolean addressedToThisRelay = false;
        for (TagValue tag : event.getTagsList()) {
            if (!TAG_NAME.equals(tag.getName()) || tag.getValuesCount() == 0) {
                continue;
            }
            String value = tag.getValues(0);
            if (ALL_RELAYS.equals(value)) {
                addressed = true;
                addressedToThisRelay = true;
            } else {
                Optional<String> host = RelayUri.tryParse(value).map(it -> it.getUri().getHost());
                if (host.isPresent()) {
                    addressed = true;
                    addressedToThisRelay |= relayHosts.contains(normalize(host.get()));
                }
            }
        }

        if (!addressed) {
            errors.rejectValue("tagsList", "nip62.relay.missing", "invalid: Missing relay tag.");
        } else if (!addressedToThisRelay && !relayHosts.isEmpty()) {
            errors.rejectValue("tagsList", "nip62.relay.mismatch", "blocked: Request to vanish is not addressed to this relay.");
        }
    }
}
