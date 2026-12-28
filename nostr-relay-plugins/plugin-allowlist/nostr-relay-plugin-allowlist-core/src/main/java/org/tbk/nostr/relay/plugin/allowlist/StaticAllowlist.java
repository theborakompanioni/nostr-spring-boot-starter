package org.tbk.nostr.relay.plugin.allowlist;

import fr.acinq.bitcoin.XonlyPublicKey;

import java.util.Collection;
import java.util.Set;

/**
 * A fixed list of public keys. An empty list allows nobody.
 */
public class StaticAllowlist implements Allowlist {

    private final Set<XonlyPublicKey> allowed;

    public StaticAllowlist(Collection<XonlyPublicKey> allowed) {
        this.allowed = Set.copyOf(allowed);
    }

    @Override
    public boolean isAllowed(XonlyPublicKey pubkey) {
        return allowed.contains(pubkey);
    }
}
