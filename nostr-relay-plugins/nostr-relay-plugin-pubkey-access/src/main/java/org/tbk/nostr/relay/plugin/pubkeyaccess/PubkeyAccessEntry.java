package org.tbk.nostr.relay.plugin.pubkeyaccess;

import fr.acinq.bitcoin.XonlyPublicKey;

import javax.annotation.Nullable;
import java.time.Instant;

/**
 * A public key that is allowed or banned.
 */
public record PubkeyAccessEntry(XonlyPublicKey pubkey, Status status, @Nullable String reason, Instant updatedAt) {

    public enum Status {
        ALLOWED,
        BANNED
    }
}
