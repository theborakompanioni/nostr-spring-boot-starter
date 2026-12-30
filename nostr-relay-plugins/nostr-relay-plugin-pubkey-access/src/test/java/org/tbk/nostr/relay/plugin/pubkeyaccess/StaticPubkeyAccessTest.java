package org.tbk.nostr.relay.plugin.pubkeyaccess;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.identity.SimpleSigner;

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.emptyIterable;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;

class StaticPubkeyAccessTest {

    private static XonlyPublicKey key() {
        return SimpleSigner.random().getPublicKey();
    }

    @Test
    void itShouldAllowAndBanNobodyIfEmpty() {
        StaticPubkeyAccess access = new StaticPubkeyAccess(List.of(), List.of());

        assertThat(access.isAllowed(key()), is(false));
        assertThat(access.isBanned(key()), is(false));
        assertThat(access.allowed(), is(emptyIterable()));
    }

    @Test
    void itShouldAllowAndBanListedKeysOnly() {
        XonlyPublicKey allowed = key();
        XonlyPublicKey banned = key();
        StaticPubkeyAccess access = new StaticPubkeyAccess(List.of(allowed, allowed), List.of(banned));

        assertThat(access.isAllowed(allowed), is(true));
        assertThat(access.isAllowed(banned), is(false));
        assertThat(access.isAllowed(key()), is(false));
        assertThat(access.isBanned(banned), is(true));
        assertThat(access.isBanned(allowed), is(false));
        assertThat(access.isBanned(key()), is(false));
        assertThat(access.allowed(), contains(allowed));
    }

    @Test
    void itShouldRefuseAKeyInBothLists() {
        XonlyPublicKey both = key();
        List<XonlyPublicKey> list = List.of(both);

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new StaticPubkeyAccess(list, list));
        assertThat(e.getMessage(), containsString(both.value.toHex()));
    }
}
