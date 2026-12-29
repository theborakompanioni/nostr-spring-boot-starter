package org.tbk.nostr.relay.plugin;

import fr.acinq.bitcoin.XonlyPublicKey;

import javax.annotation.Nullable;

/**
 * Changes which keys are allowed or banned.
 *
 * <p>Provided by one plugin, used by others. Not to be implemented outside this project: methods may be added.
 */
@Experimental
public interface PubkeyAccessManager extends PubkeyAccess {

    /**
     * Allows a key, unless it is banned: bans must be lifted explicitly.
     *
     * @return {@code false} if the key is banned
     */
    boolean allow(XonlyPublicKey key, @Nullable String reason);

    /**
     * Removes a key from the allowed ones. Does not lift bans.
     */
    void unallow(XonlyPublicKey key);

    /**
     * Bans a key, also if it is allowed: it is not allowed anymore then.
     */
    void ban(XonlyPublicKey key, @Nullable String reason);

    /**
     * Lifts a ban. The key is not allowed again.
     */
    void unban(XonlyPublicKey key);
}
