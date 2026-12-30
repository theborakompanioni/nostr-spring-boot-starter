package org.tbk.nostr.relay.support.plugin;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.identity.SimpleSigner;

import java.net.InetSocketAddress;
import java.util.Map;
import java.util.Optional;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.when;

class ContextClientTest {

    // names are up to the application
    @Test
    void itShouldSkipLoginsWithoutAPublicKey() {
        XonlyPublicKey key = SimpleSigner.random().getPublicKey();
        PluginTestContext client = new PluginTestContext().login("alice").login(key);

        assertThat(new ContextClient(client.context).authenticatedKeys(), contains(key));
    }

    // the session of Jetty does not know forwarded addresses
    @Test
    void itShouldPreferTheAddressOfTheHandshake() {
        PluginTestContext client = new PluginTestContext().address(new InetSocketAddress("127.0.0.1", 50000));
        InetSocketAddress forwarded = new InetSocketAddress("192.0.2.1", 50000);
        when(client.session.getAttributes()).thenReturn(Map.of(ClientAddress.SESSION_ATTRIBUTE, forwarded));

        assertThat(new ContextClient(client.context).address(), is(Optional.of(forwarded.getAddress())));
    }

    @Test
    void itShouldNotReplaceAnUnresolvedAddress() {
        PluginTestContext client = new PluginTestContext().address(new InetSocketAddress("127.0.0.1", 50000));
        when(client.session.getAttributes())
                .thenReturn(Map.of(ClientAddress.SESSION_ATTRIBUTE, InetSocketAddress.createUnresolved("unknown", 0)));

        assertThat(new ContextClient(client.context).address(), is(Optional.empty()));
    }

    // e.g. a handler registered by the application
    @Test
    void itShouldUseTheAddressOfTheSessionOtherwise() {
        InetSocketAddress address = new InetSocketAddress("192.0.2.1", 50000);

        assertThat(new ContextClient(new PluginTestContext().address(address).context).address(), is(Optional.of(address.getAddress())));
        assertThat(new ContextClient(new PluginTestContext().context).address(), is(Optional.empty()));
    }

    @Test
    void itShouldTrustSessionsOfTheTrustedPort() {
        PluginTestContext client = new PluginTestContext();
        when(client.session.getAttributes()).thenReturn(Map.of(TrustedPort.SESSION_ATTRIBUTE, true));

        assertThat(new ContextClient(client.context).isTrusted(), is(true));
    }

    @Test
    void itShouldNotTrustOtherSessions() {
        assertThat(new ContextClient(new PluginTestContext().context).isTrusted(), is(false));
    }
}
