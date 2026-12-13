package org.tbk.nostr.relay.config.nip11;

import org.tbk.nostr.nip11.RelayInfoDocument;

/**
 * Changes the relay information document (NIP-11) after the configured values have been applied.
 */
@FunctionalInterface
public interface RelayInfoDocumentCustomizer {

    void customize(RelayInfoDocument.Builder document, RelayInfoDocument.Limitation.Builder limitation);
}
