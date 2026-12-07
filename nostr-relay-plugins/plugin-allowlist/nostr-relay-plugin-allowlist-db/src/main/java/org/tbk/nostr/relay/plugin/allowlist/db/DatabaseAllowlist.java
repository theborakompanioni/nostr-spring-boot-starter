package org.tbk.nostr.relay.plugin.allowlist.db;

import fr.acinq.bitcoin.XonlyPublicKey;
import lombok.RequiredArgsConstructor;
import org.tbk.nostr.relay.plugin.allowlist.Allowlist;
import org.tbk.nostr.relay.plugin.allowlist.db.domain.AllowlistEntryService;

import java.time.Instant;

@RequiredArgsConstructor
public class DatabaseAllowlist implements Allowlist {

    private final AllowlistEntryService allowlistEntryService;

    @Override
    public boolean isAllowed(XonlyPublicKey pubkey) {
        if (allowlistEntryService.findFirstNotExpiredByPubkey(pubkey, Instant.now()).isPresent()) {
            return true;
        }

        // everyone is allowed if the allowlist is empty
        // TODO: caching
        return !allowlistEntryService.hasEntries();
    }
}
