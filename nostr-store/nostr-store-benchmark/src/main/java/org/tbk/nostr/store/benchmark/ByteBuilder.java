package org.tbk.nostr.store.benchmark;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * A growing byte buffer for assembling ASCII JSON without intermediate strings.
 */
final class ByteBuilder {

    private static final byte[] HEX = "0123456789abcdef".getBytes(StandardCharsets.US_ASCII);

    private byte[] bytes;

    private int length;

    ByteBuilder(int capacity) {
        this.bytes = new byte[capacity];
    }

    int length() {
        return length;
    }

    void reset() {
        length = 0;
    }

    void truncate(int newLength) {
        length = Math.min(length, newLength);
    }

    byte last() {
        return bytes[length - 1];
    }

    void setLast(byte value) {
        bytes[length - 1] = value;
    }

    byte[] toByteArray() {
        return Arrays.copyOf(bytes, length);
    }

    ByteBuilder append(byte value) {
        ensure(1);
        bytes[length++] = value;
        return this;
    }

    ByteBuilder append(char value) {
        return append((byte) value);
    }

    ByteBuilder append(byte[] source) {
        return append(source, 0, source.length);
    }

    ByteBuilder append(byte[] source, int offset, int count) {
        ensure(count);
        System.arraycopy(source, offset, bytes, length, count);
        length += count;
        return this;
    }

    ByteBuilder append(ByteBuilder other) {
        return append(other.bytes, 0, other.length);
    }

    /**
     * Appends a string of ASCII characters.
     */
    ByteBuilder append(String ascii) {
        int count = ascii.length();
        ensure(count);
        for (int i = 0; i < count; i++) {
            bytes[length++] = (byte) ascii.charAt(i);
        }
        return this;
    }

    ByteBuilder appendNumber(long value) {
        if (value < 0) {
            throw new IllegalArgumentException("'value' must not be negative");
        }
        int digits = 1;
        for (long rest = value; rest >= 10; rest /= 10) {
            digits++;
        }
        ensure(digits);
        long rest = value;
        for (int i = length + digits - 1; i >= length; i--) {
            bytes[i] = (byte) ('0' + rest % 10);
            rest /= 10;
        }
        length += digits;
        return this;
    }

    ByteBuilder appendHex(byte[] source, int offset, int count) {
        ensure(count * 2);
        for (int i = offset; i < offset + count; i++) {
            bytes[length++] = HEX[(source[i] >> 4) & 0xf];
            bytes[length++] = HEX[source[i] & 0xf];
        }
        return this;
    }

    /**
     * Appends ASCII text as the inside of a JSON string, escaping quotes and backslashes.
     */
    ByteBuilder appendJsonEscaped(ByteBuilder text) {
        ensure(text.length * 2);
        for (int i = 0; i < text.length; i++) {
            byte value = text.bytes[i];
            if (value == '"' || value == '\\') {
                bytes[length++] = '\\';
            }
            bytes[length++] = value;
        }
        return this;
    }

    private void ensure(int additional) {
        if (length + additional > bytes.length) {
            bytes = Arrays.copyOf(bytes, Math.max(bytes.length * 2, length + additional));
        }
    }
}
