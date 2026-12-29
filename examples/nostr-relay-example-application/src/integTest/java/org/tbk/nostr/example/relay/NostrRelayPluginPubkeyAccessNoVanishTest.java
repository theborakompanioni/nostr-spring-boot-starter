package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.relay.plugin.PubkeyAccessManager;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.tbk.nostr.example.relay.NostrRelayNip62TestBase.*;

/**
 * With NIP-62 switched off, requests to vanish are refused: the store does not get to apply them.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "sqlite-test", "plugin-pubkey-access-test", "plugin-pubkey-access-novanish-test"})
class NostrRelayPluginPubkeyAccessNoVanishTest {

    @Autowired
    private RelayUri relayUri;

    @Autowired
    private PubkeyAccessManager access;

    @Test
    void itShouldRefuseKind62OfMember() {
        Signer signer = SimpleSigner.random();
        access.allow(signer.getPublicKey(), null);
        Event note = note(signer, "GM", now() - 10);
        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            assertThat(publish(client, note).getSuccess(), is(true));

            OkResponse ok = publish(client, vanish(signer, now(), ALL_RELAYS));
            assertThat(ok.getSuccess(), is(false));
            assertThat(ok.getMessage(), is("blocked: Requests to vanish (NIP-62) are not supported."));
            assertThat(queryAuthor(client, signer), contains(note));
        }
    }

    // passes the list (the author has events), not the relay
    @Test
    void itShouldRefuseKind62OfFormerMember() {
        Signer signer = SimpleSigner.random();
        access.allow(signer.getPublicKey(), null);
        Event note = note(signer, "GM", now() - 10);
        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            assertThat(publish(client, note).getSuccess(), is(true));
            access.unallow(signer.getPublicKey());

            OkResponse ok = publish(client, vanish(signer, now(), ALL_RELAYS));
            assertThat(ok.getSuccess(), is(false));
            assertThat(ok.getMessage(), is("blocked: Requests to vanish (NIP-62) are not supported."));
            assertThat(queryAuthor(client, signer), contains(note));
        }
    }
}
