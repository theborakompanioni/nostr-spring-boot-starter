package org.tbk.nostr.store.codec;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Binary keys of tag values: {@code tag_key = letter || value_key(value)}, at most 98 bytes.
 *
 * <p>The encoding is frozen once data exists: changing it requires rebuilding the tag index.
 */
public final class TagKeys {
    /**
     * Values up to this UTF-8 length are kept verbatim, longer ones are hashed.
     */
    public static final int MAX_VERBATIM_BYTES = 96;

    static final byte FORM_HEX = 0x00;
    static final byte FORM_TEXT = 0x01;
    static final byte FORM_HASH = 0x02;
    static final byte FORM_HASH_UTF16 = 0x03;

    private TagKeys() {
        throw new UnsupportedOperationException();
    }

    /**
     * Returns whether a tag with the given name is indexed: a single letter a-z or A-Z.
     */
    public static boolean isIndexedName(String name) {
        if (name.length() != 1) {
            return false;
        }
        char c = name.charAt(0);
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    public static byte[] valueKey(String value) {
        return encode(value, 0);
    }

    /**
     * @param letter a single letter a-z or A-Z
     */
    public static byte[] tagKey(char letter, String value) {
        if (!((letter >= 'a' && letter <= 'z') || (letter >= 'A' && letter <= 'Z'))) {
            throw new IllegalArgumentException("Tag name must be a single letter (a-z, A-Z)");
        }
        byte[] key = encode(value, 1);
        key[0] = (byte) letter;
        return key;
    }

    private static byte[] encode(String value, int offset) {
        if (isLowercaseHex64(value)) {
            byte[] key = new byte[offset + 33];
            key[offset] = FORM_HEX;
            for (int i = 0; i < 32; i++) {
                key[offset + 1 + i] = (byte) ((Character.digit(value.charAt(2 * i), 16) << 4)
                                             | Character.digit(value.charAt(2 * i + 1), 16));
            }
            return key;
        }
        if (hasUnpairedSurrogate(value)) {
            // no UTF-8 encoding exists: hash the code units, so that different strings get different keys
            return withForm(FORM_HASH_UTF16, sha256(utf16be(value)), offset);
        }
        byte[] utf8 = value.getBytes(StandardCharsets.UTF_8);
        if (utf8.length <= MAX_VERBATIM_BYTES) {
            return withForm(FORM_TEXT, utf8, offset);
        }
        return withForm(FORM_HASH, sha256(utf8), offset);
    }

    // String.getBytes would replace unpaired surrogates
    static byte[] utf16be(String value) {
        byte[] bytes = new byte[2 * value.length()];
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            bytes[2 * i] = (byte) (c >>> 8);
            bytes[2 * i + 1] = (byte) c;
        }
        return bytes;
    }

    private static byte[] withForm(byte form, byte[] payload, int offset) {
        byte[] key = new byte[offset + 1 + payload.length];
        key[offset] = form;
        System.arraycopy(payload, 0, key, offset + 1, payload.length);
        return key;
    }

    static boolean isLowercaseHex64(String value) {
        if (value.length() != 64) {
            return false;
        }
        for (int i = 0; i < 64; i++) {
            char c = value.charAt(i);
            if (!((c >= '0' && c <= '9') || (c >= 'a' && c <= 'f'))) {
                return false;
            }
        }
        return true;
    }

    static boolean hasUnpairedSurrogate(String value) {
        int length = value.length();
        for (int i = 0; i < length; i++) {
            char c = value.charAt(i);
            if (Character.isHighSurrogate(c)) {
                if (i + 1 < length && Character.isLowSurrogate(value.charAt(i + 1))) {
                    i++;
                } else {
                    return true;
                }
            } else if (Character.isLowSurrogate(c)) {
                return true;
            }
        }
        return false;
    }

    static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
