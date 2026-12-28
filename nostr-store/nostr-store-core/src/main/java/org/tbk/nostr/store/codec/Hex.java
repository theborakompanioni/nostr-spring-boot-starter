package org.tbk.nostr.store.codec;

/**
 * Lowercase hex encoding.
 */
public final class Hex {
    private static final char[] DIGITS = "0123456789abcdef".toCharArray();

    private Hex() {
        throw new UnsupportedOperationException();
    }

    public static String encode(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        append(sb, bytes);
        return sb.toString();
    }

    public static void append(StringBuilder sb, byte[] bytes) {
        for (byte b : bytes) {
            sb.append(DIGITS[(b >> 4) & 0xf]).append(DIGITS[b & 0xf]);
        }
    }

    /**
     * @return the decoded bytes, or {@code null} if the value is not lowercase hex of the given byte length
     */
    public static byte[] decodeOrNull(String hex, int byteLength) {
        if (hex.length() != byteLength * 2) {
            return null;
        }
        byte[] bytes = new byte[byteLength];
        for (int i = 0; i < byteLength; i++) {
            int hi = digit(hex.charAt(2 * i));
            int lo = digit(hex.charAt(2 * i + 1));
            if (hi < 0 || lo < 0) {
                return null;
            }
            bytes[i] = (byte) ((hi << 4) | lo);
        }
        return bytes;
    }

    private static int digit(char c) {
        if (c >= '0' && c <= '9') {
            return c - '0';
        }
        if (c >= 'a' && c <= 'f') {
            return c - 'a' + 10;
        }
        return -1;
    }
}
