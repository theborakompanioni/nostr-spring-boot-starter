package org.tbk.nostr.store.spi;

/**
 * One contiguous index range: a driver value (author or tag key, {@code null} for kind ranges) and a kind.
 */
public record Range(byte[] key, int kind) {
}
