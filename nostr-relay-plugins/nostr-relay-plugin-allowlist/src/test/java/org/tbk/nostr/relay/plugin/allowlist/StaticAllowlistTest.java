package org.tbk.nostr.relay.plugin.allowlist;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.identity.SimpleSigner;

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

class StaticAllowlistTest {

    @Test
    void itShouldAllowNobodyIfEmpty() {
        assertThat(new StaticAllowlist(List.of()).isAllowed(SimpleSigner.random().getPublicKey()), is(false));
    }

    @Test
    void itShouldAllowListedKeysOnly() {
        XonlyPublicKey listed = SimpleSigner.random().getPublicKey();
        StaticAllowlist allowlist = new StaticAllowlist(List.of(listed));

        assertThat(allowlist.isAllowed(listed), is(true));
        assertThat(allowlist.isAllowed(SimpleSigner.random().getPublicKey()), is(false));
    }
}
