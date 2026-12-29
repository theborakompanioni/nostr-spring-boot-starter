package org.tbk.nostr.relay.support.plugin;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.identity.SimpleSigner;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;

class ContextClientTest {

    // names are up to the application
    @Test
    void itShouldSkipLoginsWithoutAPublicKey() {
        XonlyPublicKey key = SimpleSigner.random().getPublicKey();
        PluginTestContext client = new PluginTestContext().login("alice").login(key);

        assertThat(new ContextClient(client.context).authenticatedKeys(), contains(key));
    }
}
