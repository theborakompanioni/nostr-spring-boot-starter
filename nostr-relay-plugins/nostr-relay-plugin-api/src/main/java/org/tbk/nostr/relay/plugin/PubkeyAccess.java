package org.tbk.nostr.relay.plugin;

import fr.acinq.bitcoin.XonlyPublicKey;

/**
 * Tells which keys are allowed or banned. A key is either of them, or neither. Holds explicit decisions only, not who is
 * trusted for other reasons.
 *
 * <p>Provided by one plugin, used by others. Not to be implemented outside this project: methods may be added.
 */
@Experimental
public interface PubkeyAccess {

    boolean isAllowed(XonlyPublicKey key);

    boolean isBanned(XonlyPublicKey key);

    /**
     * Returns all allowed keys, to go through one by one: there may be many. Changes made meanwhile may be missing.
     */
    Iterable<XonlyPublicKey> allowed();
}
