package org.tbk.nostr.nip11;

import fr.acinq.bitcoin.XonlyPublicKey;
import lombok.Singular;
import lombok.Value;
import org.tbk.nostr.util.MorePublicKeys;
import tools.jackson.jr.ob.JSON;
import tools.jackson.jr.ob.JSONComposer;
import tools.jackson.jr.ob.comp.ObjectComposer;

import javax.annotation.Nullable;
import java.net.URI;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Primary fields.
 * {
 * "name": ${string identifying relay},
 * "description": ${string with detailed information},
 * "pubkey": ${administrative contact pubkey},
 * "contact": ${administrative alternate contact},
 * "supported_nips": ${a list of NIP numbers supported by the relay},
 * "software": ${string identifying relay software URL},
 * "version": ${string version identifier}
 * }
 */
@Value
// must use @lombok.Builder instead of @Builder because of https://github.com/projectlombok/lombok/issues/3857
@lombok.Builder(builderClassName = "Builder", builderMethodName = "newBuilder")
public class RelayInfoDocument {
    private static final JSON json = JSON.std.without(JSON.Feature.WRITE_NULL_PROPERTIES);

    /**
     * A relay may select a name for use in client software.
     * This is a string, and SHOULD be less than 30 characters to avoid client truncation.
     */
    @Nullable
    String name;

    /**
     * Detailed plain-text information about the relay may be contained in the description string.
     * It is recommended that this contain no markup, formatting or line breaks for word wrapping, and simply use
     * double newline characters to separate paragraphs. There are no limitations on length.
     */
    @Nullable
    String description;

    /**
     * An administrative contact may be listed with a pubkey, in the same format as Nostr events
     * (32-byte hex for a secp256k1 public key). If a contact is listed, this provides clients with a recommended
     * address to send encrypted direct messages to a system administrator. Expected uses of this address are to
     * report abuse or illegal content, file bug reports, or request other technical assistance.
     */
    @Nullable
    XonlyPublicKey pubkey;

    /**
     * An alternative contact may be listed under the contact field as well, with the same purpose as pubkey.
     * Use of a Nostr public key and direct message SHOULD be preferred over this. Contents of this field SHOULD be a
     * URI, using schemes such as mailto or https to provide users with a means of contact.
     */
    @Nullable
    String contact;

    /**
     * As the Nostr protocol evolves, some functionality may only be available by relays that implement a specific NIP.
     * This field is an array of the integer identifiers of NIPs that are implemented in the relay. Client-side NIPs
     * SHOULD NOT be advertised, and can be ignored by clients.
     */
    @Singular("addSupportedNip")
    List<Integer> supportedNips;

    /**
     * The relay server implementation MAY be provided in the software attribute.
     * If present, this MUST be a URL to the project's homepage.
     */
    @Nullable
    URI software;

    /**
     * The relay MAY choose to publish its software version as a string attribute. The string format is defined by the
     * relay implementation. It is recommended this be a version number or commit identifier.
     */
    @Nullable
    String version;

    /**
     * A URL pointing to an image to be used as an icon for the relay. Recommended to be squared in shape.
     * @apiNote Extra field.
     */
    @Nullable
    String icon;

    /**
     * Limitations imposed by the relay on clients ("limitation" object of NIP-11).
     */
    @Nullable
    Limitation limitation;

    /**
     * Server limitations ("limitation" object of NIP-11). Only attributes that are set are serialized.
     */
    @Value
    @lombok.Builder(builderClassName = "Builder", builderMethodName = "newBuilder")
    public static class Limitation {
        /**
         * The maximum number of bytes for incoming JSON that the relay will attempt to decode and act upon.
         */
        @Nullable
        Integer maxMessageLength;

        /**
         * The total number of subscriptions that may be active on a single websocket connection.
         */
        @Nullable
        Integer maxSubscriptions;

        /**
         * The relay server will clamp each filter's {@code limit} value to this number.
         */
        @Nullable
        Integer maxLimit;

        /**
         * The maximum length of a subscription id.
         */
        @Nullable
        Integer maxSubidLength;

        /**
         * The maximum number of elements in the tags list of an event.
         */
        @Nullable
        Integer maxEventTags;

        /**
         * The maximum number of characters in the content field of an event.
         */
        @Nullable
        Integer maxContentLength;

        /**
         * New events will require at least this difficulty of PoW (NIP-13).
         */
        @Nullable
        Integer minPowDifficulty;

        /**
         * The relay requires NIP-42 authentication to happen before a new connection may perform any other action.
         */
        @Nullable
        Boolean authRequired;

        /**
         * The relay requires payment before a new connection may perform any action.
         */
        @Nullable
        Boolean paymentRequired;

        /**
         * The relay requires some kind of condition to be fulfilled to accept events.
         */
        @Nullable
        Boolean restrictedWrites;

        /**
         * Events with a {@code created_at} older than "now minus this number of seconds" are rejected.
         */
        @Nullable
        Long createdAtLowerLimit;

        /**
         * Events with a {@code created_at} newer than "now plus this number of seconds" are rejected.
         */
        @Nullable
        Long createdAtUpperLimit;

        /**
         * The maximum returned events if a filter has no {@code limit}.
         */
        @Nullable
        Integer defaultLimit;

        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            putIfNotNull(map, "max_message_length", maxMessageLength);
            putIfNotNull(map, "max_subscriptions", maxSubscriptions);
            putIfNotNull(map, "max_limit", maxLimit);
            putIfNotNull(map, "max_subid_length", maxSubidLength);
            putIfNotNull(map, "max_event_tags", maxEventTags);
            putIfNotNull(map, "max_content_length", maxContentLength);
            putIfNotNull(map, "min_pow_difficulty", minPowDifficulty);
            putIfNotNull(map, "auth_required", authRequired);
            putIfNotNull(map, "payment_required", paymentRequired);
            putIfNotNull(map, "restricted_writes", restrictedWrites);
            putIfNotNull(map, "created_at_lower_limit", createdAtLowerLimit);
            putIfNotNull(map, "created_at_upper_limit", createdAtUpperLimit);
            putIfNotNull(map, "default_limit", defaultLimit);
            return map;
        }

        static Limitation fromMap(Map<?, ?> map) {
            return Limitation.newBuilder()
                    .maxMessageLength(toInteger(map.get("max_message_length")))
                    .maxSubscriptions(toInteger(map.get("max_subscriptions")))
                    .maxLimit(toInteger(map.get("max_limit")))
                    .maxSubidLength(toInteger(map.get("max_subid_length")))
                    .maxEventTags(toInteger(map.get("max_event_tags")))
                    .maxContentLength(toInteger(map.get("max_content_length")))
                    .minPowDifficulty(toInteger(map.get("min_pow_difficulty")))
                    .authRequired(toBoolean(map.get("auth_required")))
                    .paymentRequired(toBoolean(map.get("payment_required")))
                    .restrictedWrites(toBoolean(map.get("restricted_writes")))
                    .createdAtLowerLimit(toLong(map.get("created_at_lower_limit")))
                    .createdAtUpperLimit(toLong(map.get("created_at_upper_limit")))
                    .defaultLimit(toInteger(map.get("default_limit")))
                    .build();
        }

        private static void putIfNotNull(Map<String, Object> map, String key, @Nullable Object value) {
            if (value != null) {
                map.put(key, value);
            }
        }

        @Nullable
        private static Integer toInteger(@Nullable Object value) {
            return value instanceof Number number ? number.intValue() : null;
        }

        @Nullable
        private static Long toLong(@Nullable Object value) {
            return value instanceof Number number ? number.longValue() : null;
        }

        @Nullable
        private static Boolean toBoolean(@Nullable Object value) {
            return value instanceof Boolean bool ? bool : null;
        }
    }

    public String toJson() {
        return RelayInfoDocument.toJson(this);
    }

    public static String toJson(RelayInfoDocument doc) {
        try {
            ObjectComposer<JSONComposer<String>> jsonComposer = json.composeString().startObject();

            if (doc.name != null) {
                jsonComposer.put("name", doc.name);
            }
            if (doc.description != null) {
                jsonComposer.put("description", doc.description);
            }
            if (doc.pubkey != null) {
                jsonComposer.put("pubkey", doc.pubkey.value.toHex());
            }
            if (doc.contact != null) {
                jsonComposer.put("contact", doc.contact);
            }

            jsonComposer.putObject("supported_nips", doc.getSupportedNips());

            if (doc.software != null) {
                jsonComposer.put("software", doc.software.toString());
            }
            if (doc.version != null) {
                jsonComposer.put("version", doc.version);
            }
            if (doc.icon != null) {
                jsonComposer.put("icon", doc.icon);
            }
            if (doc.limitation != null) {
                jsonComposer.putObject("limitation", doc.limitation.toMap());
            }
            return jsonComposer.end().finish();
        } catch (Exception e) {
            throw new RuntimeException("Error while serializing object to json", e);
        }
    }

    public static RelayInfoDocument fromJson(String value) {
        return fromJson(value, RelayInfoDocument.newBuilder());
    }

    static RelayInfoDocument fromJson(String val, RelayInfoDocument.Builder builder) {
        try {
            return fromMap(json.mapFrom(val), builder);
        } catch (Exception e) {
            throw new RuntimeException("Error while parsing object from json", e);
        }
    }

    private static RelayInfoDocument fromMap(Map<String, Object> map, Builder builder) {
        Object name = map.get("name");
        Object description = map.get("description");
        Object pubkey = map.get("pubkey");
        Object contact = map.get("contact");
        @SuppressWarnings("unchecked")
        Collection<Object> supportedNips = (Collection<Object>) map.get("supported_nips");
        Object software = map.get("software");
        Object version = map.get("version");
        Object icon = map.get("icon");
        Object limitation = map.get("limitation");

        return builder
                .name(name == null ? null : String.valueOf(name))
                .description(description == null ? null : String.valueOf(description))
                .pubkey(pubkey == null ? null : MorePublicKeys.fromHex(String.valueOf(pubkey)))
                .contact(contact == null ? null : String.valueOf(contact))
                .supportedNips(supportedNips == null ? Collections.emptyList() : supportedNips.stream()
                        .mapToInt(it -> Integer.parseInt(String.valueOf(it)))
                        .boxed().toList())
                .software(software == null ? null : URI.create(String.valueOf(software)))
                .version(version == null ? null : String.valueOf(version))
                .icon(icon == null ? null : String.valueOf(icon))
                .limitation(limitation instanceof Map<?, ?> limitationMap ? Limitation.fromMap(limitationMap) : null)
                .build();
    }
}
