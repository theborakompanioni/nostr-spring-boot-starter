package org.tbk.nostr.store.codec;

import org.tbk.nostr.proto.Event;

import java.util.List;

/**
 * An event with everything the store derives from it, computed before a transaction is opened.
 *
 * @param tagsJson    the canonical JSON array of the tags
 * @param contentJson the canonical JSON string literal of the content (quotes and escapes included)
 * @param dKey        {@code null} for regular events
 * @param expiresAt   {@code null} without a valid expiration tag
 * @param tagKeys     the distinct keys of the indexed tags
 */
public record PreparedEvent(Event event,
                            byte[] id,
                            byte[] pubkey,
                            byte[] sig,
                            long createdAt,
                            int kind,
                            String tagsJson,
                            String contentJson,
                            byte[] dKey,
                            Long expiresAt,
                            List<byte[]> tagKeys) {
}
