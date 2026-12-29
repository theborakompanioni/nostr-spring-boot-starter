package org.tbk.nostr.relay.plugin;

/**
 * Adds what a plugin does to the relay information document (NIP-11). Called once on startup.
 */
@Experimental
public interface RelayInfoContributor {

    void contribute(RelayInfo info);
}
