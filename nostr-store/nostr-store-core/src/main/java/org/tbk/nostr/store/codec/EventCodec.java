package org.tbk.nostr.store.codec;

import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.TagValue;
import org.tbk.nostr.proto.json.JsonReader;
import org.tbk.nostr.proto.json.JsonWriter;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Converts events to what is stored and indexed.
 */
public final class EventCodec {
    private static final String EXPIRATION = "expiration";
    private static final String SIGNING_PREFIX = "[0,\"";

    private EventCodec() {
        throw new UnsupportedOperationException();
    }

    /**
     * @param verifyId whether the id must be the hash of the serialized event
     * @throws InvalidEventException if the event cannot be stored
     */
    public static PreparedEvent prepare(Event event, boolean verifyId) {
        if (event.getId().size() != 32) {
            throw new InvalidEventException("Invalid id.");
        }
        if (event.getPubkey().size() != 32) {
            throw new InvalidEventException("Invalid pubkey.");
        }
        if (event.getSig().size() != 64) {
            throw new InvalidEventException("Invalid signature.");
        }
        if (event.getKind() < 0 || event.getKind() > Kinds.MAX) {
            throw new InvalidEventException("Invalid kind.");
        }
        if (event.getCreatedAt() < 0) {
            throw new InvalidEventException("Invalid created_at.");
        }

        String signing = JsonWriter.toJsonForSigning(event);
        byte[] id = event.getId().toByteArray();
        if (verifyId && !Arrays.equals(id, TagKeys.sha256(signing.getBytes(StandardCharsets.UTF_8)))) {
            throw new InvalidEventException("Invalid id: does not match the event.");
        }

        int tagsStart = tagsStart(signing);
        int tagsEnd = arrayEnd(signing, tagsStart);
        String tagsJson = signing.substring(tagsStart, tagsEnd);
        String contentJson = signing.substring(tagsEnd + 1, signing.length() - 1);
        if (signing.charAt(tagsEnd) != ',' || contentJson.length() < 2 || contentJson.charAt(0) != '"') {
            throw new IllegalStateException("Unexpected serialization of event");
        }

        return new PreparedEvent(event, id, event.getPubkey().toByteArray(), event.getSig().toByteArray(),
                event.getCreatedAt(), event.getKind(), tagsJson, contentJson,
                dKey(event.getKind(), event.getTagsList()), expiresAt(event.getTagsList()), tagKeys(event.getTagsList()));
    }

    /**
     * The key of the address: {@code null} for regular events, the key of {@code ""} for replaceable events and the
     * key of the first value of the first {@code d} tag (or {@code ""}) for addressable events.
     */
    public static byte[] dKey(int kind, List<TagValue> tags) {
        if (Kinds.isReplaceable(kind)) {
            return TagKeys.valueKey("");
        }
        if (Kinds.isAddressable(kind)) {
            return TagKeys.valueKey(identifier(tags));
        }
        return null;
    }

    /**
     * The first value of the first {@code d} tag, or {@code ""}.
     */
    public static String identifier(List<TagValue> tags) {
        for (TagValue tag : tags) {
            if ("d".equals(tag.getName())) {
                return tag.getValuesCount() > 0 ? tag.getValues(0) : "";
            }
        }
        return "";
    }

    /**
     * The first {@code expiration} tag whose value is a non-negative decimal integer that fits 64 bits.
     */
    public static Long expiresAt(List<TagValue> tags) {
        for (TagValue tag : tags) {
            if (EXPIRATION.equals(tag.getName()) && tag.getValuesCount() > 0) {
                Long value = parseDecimal(tag.getValues(0));
                if (value != null) {
                    return value;
                }
            }
        }
        return null;
    }

    private static Long parseDecimal(String value) {
        if (value.isEmpty() || value.length() > 19) {
            return null;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c < '0' || c > '9') {
                return null;
            }
        }
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /**
     * The distinct keys of the indexed tags: single-letter tags with a value (only the first value is indexed).
     */
    public static List<byte[]> tagKeys(List<TagValue> tags) {
        List<byte[]> keys = new ArrayList<>(tags.size());
        Set<ByteBuffer> seen = new HashSet<>();
        for (TagValue tag : tags) {
            if (tag.getValuesCount() > 0 && TagKeys.isIndexedName(tag.getName())) {
                byte[] key = TagKeys.tagKey(tag.getName().charAt(0), tag.getValues(0));
                if (seen.add(ByteBuffer.wrap(key))) {
                    keys.add(key);
                }
            }
        }
        return keys;
    }

    /**
     * Reads the tags of a stored event.
     */
    public static List<TagValue> parseTags(String tagsJson) {
        return JsonReader.fromJsonPartial("{\"tags\":" + tagsJson + "}", Event.newBuilder()).getTagsList();
    }

    private static int tagsStart(String signing) {
        // [0,"<pubkey>",<created_at>,<kind>,<tags>,<content>]
        int index = SIGNING_PREFIX.length() + 64 + 2;
        if (!signing.startsWith(SIGNING_PREFIX) || signing.length() < index) {
            throw new IllegalStateException("Unexpected serialization of event");
        }
        index = signing.indexOf(',', index) + 1;
        index = signing.indexOf(',', index) + 1;
        if (index <= 0 || signing.charAt(index) != '[') {
            throw new IllegalStateException("Unexpected serialization of event");
        }
        return index;
    }

    /**
     * @return the index after the closing bracket of the array starting at the given index
     */
    private static int arrayEnd(String json, int start) {
        int depth = 0;
        boolean inString = false;
        for (int i = start; i < json.length(); i++) {
            char c = json.charAt(i);
            if (inString) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    inString = false;
                }
            } else if (c == '"') {
                inString = true;
            } else if (c == '[') {
                depth++;
            } else if (c == ']' && --depth == 0) {
                return i + 1;
            }
        }
        throw new IllegalStateException("Unexpected serialization of event");
    }
}
