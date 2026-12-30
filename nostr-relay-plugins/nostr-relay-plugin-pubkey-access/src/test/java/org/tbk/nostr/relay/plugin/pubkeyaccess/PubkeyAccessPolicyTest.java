package org.tbk.nostr.relay.plugin.pubkeyaccess;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.relay.plugin.Decision;
import org.tbk.nostr.relay.plugin.PubkeyAccess;
import org.tbk.nostr.relay.plugin.PublishRequest;

import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.mockito.Mockito.*;

class PubkeyAccessPolicyTest {

    private static final XonlyPublicKey ALLOWED = SimpleSigner.random().getPublicKey();

    private static final XonlyPublicKey BANNED = SimpleSigner.random().getPublicKey();

    private static final XonlyPublicKey OTHER = SimpleSigner.random().getPublicKey();

    private static Decision check(boolean restricted, XonlyPublicKey author) {
        PublishRequest request = mock(PublishRequest.class);
        when(request.author()).thenReturn(author);
        return new PubkeyAccessPolicy(new StaticPubkeyAccess(List.of(ALLOWED), List.of(BANNED)), restricted).check(request);
    }

    @Test
    void itShouldAcceptAllowedKeysOnlyIfRestricted() {
        assertThat(check(true, ALLOWED), is(Decision.accept()));
        assertThat(check(true, BANNED), is(Decision.blocked("pubkey is banned.")));
        assertThat(check(true, OTHER), is(Decision.notAllowed("pubkey is not allowed.")));
    }

    @Test
    void itShouldAcceptEveryoneButBannedKeysIfOpen() {
        assertThat(check(false, ALLOWED), is(Decision.accept()));
        assertThat(check(false, BANNED), is(Decision.blocked("pubkey is banned.")));
        assertThat(check(false, OTHER), is(Decision.accept()));
    }

    // a lookup may be a query
    @Test
    void itShouldLookUpOnceIfAccepted() {
        PubkeyAccess access = mock(PubkeyAccess.class);
        when(access.isAllowed(ALLOWED)).thenReturn(true);
        PublishRequest request = mock(PublishRequest.class);
        when(request.author()).thenReturn(ALLOWED);

        assertThat(new PubkeyAccessPolicy(access, true).check(request), is(Decision.accept()));
        verify(access, only()).isAllowed(ALLOWED);

        clearInvocations(access);
        assertThat(new PubkeyAccessPolicy(access, false).check(request), is(Decision.accept()));
        verify(access, only()).isBanned(ALLOWED);
    }
}
