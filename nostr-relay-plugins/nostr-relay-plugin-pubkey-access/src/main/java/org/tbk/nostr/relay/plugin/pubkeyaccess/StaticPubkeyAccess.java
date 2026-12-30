package org.tbk.nostr.relay.plugin.pubkeyaccess;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.tbk.nostr.relay.plugin.PubkeyAccess;

import java.util.Collection;
import java.util.Set;

/**
 * Fixed lists of allowed and banned public keys.
 */
public class StaticPubkeyAccess implements PubkeyAccess {

    private final Set<XonlyPublicKey> allowed;

    private final Set<XonlyPublicKey> banned;

    /**
     * @throws IllegalArgumentException if a key is both allowed and banned
     */
    public StaticPubkeyAccess(Collection<XonlyPublicKey> allowed, Collection<XonlyPublicKey> banned) {
        this.allowed = Set.copyOf(allowed);
        this.banned = Set.copyOf(banned);
        this.allowed.stream().filter(this.banned::contains).findFirst().ifPresent(it -> {
            throw new IllegalArgumentException("pubkey is both allowed and banned: " + it.value.toHex());
        });
    }

    @Override
    public boolean isAllowed(XonlyPublicKey key) {
        return allowed.contains(key);
    }

    @Override
    public boolean isBanned(XonlyPublicKey key) {
        return banned.contains(key);
    }

    @Override
    public Iterable<XonlyPublicKey> allowed() {
        return allowed;
    }
}
