package org.tbk.nostr.example.relay;

import com.google.protobuf.ByteString;
import fr.acinq.bitcoin.XonlyPublicKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nip11.RelayInfoDocument;
import org.tbk.nostr.persona.Persona;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.relay.plugin.allowlist.jdbc.JdbcAllowlist;
import org.tbk.nostr.template.NostrTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.tbk.nostr.example.relay.NostrRelayNip62TestBase.*;

/**
 * The allowlist from the database, executed against all supported databases.
 */
abstract class NostrRelayPluginAllowlistTestBase {
    static final String BLOCKED = "blocked: pubkey is not allowed.";

    @Autowired
    private RelayUri relayUri;

    @Autowired
    private JdbcAllowlist allowlist;

    @Autowired
    private NostrTemplate nostrTemplate;

    private final List<XonlyPublicKey> added = new ArrayList<>();

    private Signer allowed() {
        Signer signer = SimpleSigner.random();
        allowlist.allow(signer.getPublicKey(), "test", null);
        added.add(signer.getPublicKey());
        return signer;
    }

    @AfterEach
    void removeAdded() {
        added.forEach(allowlist::remove);
    }

    @Test
    void itShouldAcceptEventOfListedAuthor() {
        Signer signer = allowed();
        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            OkResponse ok = publish(client, note(signer, "GM", now()));
            assertThat(ok.getMessage(), ok.getSuccess(), is(true));
        }
    }

    @Test
    void itShouldRefuseEventOfAuthorNotOnTheList() {
        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            OkResponse ok = publish(client, note(SimpleSigner.random(), "GM", now()));
            assertThat(ok.getSuccess(), is(false));
            assertThat(ok.getMessage(), is(BLOCKED));
        }
    }

    @Test
    void itShouldRefuseEventOfExpiredEntry() {
        Signer signer = SimpleSigner.random();
        allowlist.allow(signer.getPublicKey(), null, Instant.now().minusSeconds(1));
        added.add(signer.getPublicKey());
        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            OkResponse ok = publish(client, note(signer, "GM", now()));
            assertThat(ok.getMessage(), is(BLOCKED));
        }
    }

    @Test
    void itShouldApplyVanishOfAuthorRemovedFromTheList() {
        Signer signer = allowed();
        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            assertThat(publish(client, note(signer, "GM", now() - 10)).getSuccess(), is(true));
            allowlist.remove(signer.getPublicKey());

            assertThat(publish(client, note(signer, "still here?", now())).getMessage(), is(BLOCKED));
            Event vanish = vanish(signer, now(), ALL_RELAYS);
            OkResponse ok = publish(client, vanish);
            assertThat(ok.getMessage(), ok.getSuccess(), is(true));
            awaitNoEvents(client, signer);

            // e.g. if the client missed the answer
            OkResponse repeated = publish(client, vanish);
            assertThat(repeated.getMessage(), repeated.getSuccess(), is(true));
            assertThat(repeated.getMessage(), startsWith("duplicate:"));
        }
    }

    @Test
    void itShouldRefuseVanishOfUnknownAuthor() {
        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            OkResponse ok = publish(client, vanish(SimpleSigner.random(), now(), ALL_RELAYS));
            assertThat(ok.getSuccess(), is(false));
            assertThat(ok.getMessage(), is(BLOCKED));
        }
    }

    // the signature is checked before the list: a forged event costs no lookup in the store
    @Test
    void itShouldCheckTheSignatureFirst() {
        Event signed = vanish(SimpleSigner.random(), now(), ALL_RELAYS);
        byte[] sig = signed.getSig().toByteArray();
        sig[0] ^= 1;
        Event forged = signed.toBuilder().setSig(ByteString.copyFrom(sig)).build();
        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            OkResponse ok = publish(client, forged);
            assertThat(ok.getSuccess(), is(false));
            assertThat(ok.getMessage(), startsWith("invalid:"));
        }
    }

    // gift wraps are signed with one-time keys: not on the list
    @Test
    void itShouldRefuseGiftWrapToListedUser() {
        Signer recipient = allowed();
        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            OkResponse ok = publish(client, giftWrap(recipient, now()));
            assertThat(ok.getMessage(), is(BLOCKED));
        }
    }

    @Test
    void itShouldAnswerReqOfUnlistedClients() {
        Signer signer = allowed();
        Event note = note(signer, "GM", now());
        try (RawNostrClient author = RawNostrClient.connect(relayUri); RawNostrClient reader = RawNostrClient.connect(relayUri)) {
            assertThat(publish(author, note).getSuccess(), is(true));
            assertThat(queryAuthor(reader, signer), contains(note));
        }
    }

    @Test
    void itShouldAdvertiseRestrictedWrites() {
        RelayInfoDocument relayInfo = nostrTemplate.fetchRelayInfoDocument()
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();
        assertThat(relayInfo.getLimitation().getRestrictedWrites(), is(true));
    }

    @Test
    void itShouldNotAllowPersonasByDefault() {
        assertThat(allowlist.isAllowed(Persona.alice().deriveAccount(0).getPublicKey()), is(false));
    }
}
