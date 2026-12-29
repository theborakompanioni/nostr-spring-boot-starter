package org.tbk.nostr.relay.plugin.allowlist.jdbc;

import fr.acinq.bitcoin.XonlyPublicKey;
import javax.annotation.Nullable;

import java.time.Instant;

/**
 * An entry of the database allowlist.
 *
 * @param expiresAt when the entry stops counting, {@code null} for never
 */
public record AllowlistEntry(XonlyPublicKey pubkey, @Nullable String reason, Instant createdAt, @Nullable Instant expiresAt) {
}
