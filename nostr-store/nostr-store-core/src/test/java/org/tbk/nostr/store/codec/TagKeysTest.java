package org.tbk.nostr.store.codec;

import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

class TagKeysTest {

    private static byte[] sha256(byte[] bytes) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(bytes);
    }

    private static byte[] concat(int form, byte[] payload) {
        byte[] key = new byte[payload.length + 1];
        key[0] = (byte) form;
        System.arraycopy(payload, 0, key, 1, payload.length);
        return key;
    }

    @Test
    void itShouldPackLowercaseHex() {
        String hex = "00ff".repeat(16);
        assertThat(TagKeys.valueKey(hex)).isEqualTo(concat(0, HexFormat.of().parseHex(hex))).hasSize(33);
    }

    @Test
    void itShouldKeepOtherValuesVerbatim() {
        // uppercase or shorter hex is text
        for (String value : new String[]{"", "nostr", "00FF".repeat(16), "00ff".repeat(15), "00ff".repeat(16) + "0", "ä 😀",
                "x".repeat(96)}) {
            assertThat(TagKeys.valueKey(value)).as(value).isEqualTo(concat(1, value.getBytes(StandardCharsets.UTF_8)));
        }
    }

    @Test
    void itShouldHashLongValues() throws Exception {
        String ascii = "x".repeat(97);
        assertThat(TagKeys.valueKey(ascii)).isEqualTo(concat(2, sha256(ascii.getBytes(StandardCharsets.UTF_8))));
        // 96 bytes are counted, not 96 characters
        String umlauts = "ä".repeat(49);
        assertThat(TagKeys.valueKey(umlauts)).isEqualTo(concat(2, sha256(umlauts.getBytes(StandardCharsets.UTF_8))));
        assertThat(TagKeys.valueKey("ä".repeat(48))).hasSize(97);
    }

    @Test
    void itShouldHashValuesWithUnpairedSurrogates() throws Exception {
        // CHECKSTYLE IGNORE AvoidEscapedUnicodeCharacters FOR NEXT 7 LINES
        for (String value : new String[]{"\ud83d", "a\ude00b", "\ude00\ud83d", "ok 😀 then \ud83d"}) {
            assertThat(TagKeys.valueKey(value)).as(value).isEqualTo(concat(3, sha256(TagKeys.utf16be(value))));
        }
        assertThat(TagKeys.utf16be("a\ud83d")).isEqualTo(new byte[]{0, 'a', (byte) 0xd8, 0x3d});
        // they would all encode to "?" in UTF-8
        assertThat(TagKeys.valueKey("\ud83d")).isNotEqualTo(TagKeys.valueKey("\ud83e")).isNotEqualTo(TagKeys.valueKey("?"));
    }

    @Test
    void itShouldPrefixTheLetter() {
        assertThat(TagKeys.tagKey('e', "x")).isEqualTo(new byte[]{'e', 1, 'x'});
        assertThat(TagKeys.tagKey('E', "x")).isNotEqualTo(TagKeys.tagKey('e', "x"));
        assertThat(TagKeys.tagKey('p', "ab".repeat(32))).hasSize(34);
    }

    @Test
    void itShouldIndexSingleLettersOnly() {
        assertThat(TagKeys.isIndexedName("e")).isTrue();
        assertThat(TagKeys.isIndexedName("Z")).isTrue();
        for (String name : new String[]{"", "ee", "-", "1", "é", "expiration", " "}) {
            assertThat(TagKeys.isIndexedName(name)).as(name).isFalse();
        }
    }

    @Test
    void itShouldMapDifferentValuesToDifferentKeys() {
        Random random = new Random(1);
        Map<ByteBuffer, String> seen = new HashMap<>();
        for (int i = 0; i < 50_000; i++) {
            String value = randomValue(random);
            byte[] key = TagKeys.valueKey(value);

            assertThat(key.length).isBetween(1, 1 + TagKeys.MAX_VERBATIM_BYTES);
            assertThat(TagKeys.valueKey(value)).isEqualTo(key);
            String other = seen.putIfAbsent(ByteBuffer.wrap(key), value);
            if (other != null) {
                assertThat(other).isEqualTo(value);
            }
            // verbatim forms can be read back
            if (key[0] == 0) {
                assertThat(HexFormat.of().formatHex(key, 1, key.length)).isEqualTo(value);
            } else if (key[0] == 1) {
                assertThat(new String(key, 1, key.length - 1, StandardCharsets.UTF_8)).isEqualTo(value);
            }
            assertThat(Arrays.copyOfRange(TagKeys.tagKey('t', value), 1, key.length + 1)).isEqualTo(key);
        }
    }

    static String randomValue(Random random) {
        return switch (random.nextInt(6)) {
            case 0 -> HexFormat.of().formatHex(bytes(random, 32));
            case 1 -> HexFormat.of().withUpperCase().formatHex(bytes(random, 32));
            case 2 -> HexFormat.of().formatHex(bytes(random, 1 + random.nextInt(60)));
            case 3 -> randomChars(random, random.nextInt(4), 0x80);
            case 4 -> randomChars(random, random.nextInt(150), 0x250);
            // any char: unpaired surrogates included
            default -> randomChars(random, 1 + random.nextInt(60), 0x10000);
        };
    }

    private static byte[] bytes(Random random, int length) {
        byte[] bytes = new byte[length];
        random.nextBytes(bytes);
        return bytes;
    }

    private static String randomChars(Random random, int length, int bound) {
        StringBuilder value = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            value.append((char) random.nextInt(bound));
        }
        return value.toString();
    }
}
