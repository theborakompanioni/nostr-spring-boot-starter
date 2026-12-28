package org.tbk.nostr.store;

/**
 * @param approximate whether events may have been counted more than once (NIP-45 permits approximate counts)
 */
public record CountResult(long count, boolean approximate) {
}
