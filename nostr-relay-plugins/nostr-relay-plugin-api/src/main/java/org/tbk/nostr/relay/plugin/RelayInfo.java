package org.tbk.nostr.relay.plugin;

/**
 * The parts of the relay information document (NIP-11) plugins can add to. Implemented by the relay.
 */
@Experimental
public interface RelayInfo {

    /**
     * Adds a NIP to the supported ones.
     */
    void supportedNip(int nip);

    /**
     * Tells that not everyone may publish.
     */
    void restrictedWrites();
}
