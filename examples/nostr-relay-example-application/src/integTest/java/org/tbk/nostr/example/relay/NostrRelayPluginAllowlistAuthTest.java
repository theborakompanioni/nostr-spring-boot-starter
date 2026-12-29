package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.base.RelayUri;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nips.Nip42;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.proto.Response;
import org.tbk.nostr.proto.json.JsonWriter;
import org.tbk.nostr.relay.plugin.allowlist.jdbc.JdbcAllowlist;
import org.tbk.nostr.util.MoreEvents;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.tbk.nostr.example.relay.NostrRelayNip62TestBase.*;

/**
 * Anyone can authenticate (NIP-42), only authors on the list can publish.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "sqlite-test", "nip42-test", "plugin-allowlist-test"})
class NostrRelayPluginAllowlistAuthTest {

    @Autowired
    private RelayUri relayUri;

    @Autowired
    private JdbcAllowlist allowlist;

    private final Signer listed = SimpleSigner.random();

    @AfterEach
    void removeListed() {
        allowlist.remove(listed.getPublicKey());
    }

    private static OkResponse auth(RawNostrClient client, RelayUri relayUri, Signer signer) {
        Response first = client.next();
        assertThat(first.hasAuth(), is(true));
        Event authEvent = MoreEvents.finalize(signer, Nip42.createAuthEvent(signer.getPublicKey(), first.getAuth().getChallenge(), relayUri));
        client.send("[\"AUTH\",%s]".formatted(JsonWriter.toJson(authEvent)));
        return client.next(Response::hasOk).getOk();
    }

    @Test
    void itShouldAcceptAuthButRefuseEventsOfAuthorNotOnTheList() {
        Signer signer = SimpleSigner.random();
        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            OkResponse auth = auth(client, relayUri, signer);
            assertThat(auth.getMessage(), auth.getSuccess(), is(true));

            OkResponse ok = publish(client, note(signer, "GM", now()));
            assertThat(ok.getSuccess(), is(false));
            assertThat(ok.getMessage(), is("blocked: pubkey is not allowed."));
        }
    }

    @Test
    void itShouldAcceptAuthAndEventsOfListedAuthor() {
        allowlist.allow(listed.getPublicKey(), null, null);
        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            OkResponse auth = auth(client, relayUri, listed);
            assertThat(auth.getMessage(), auth.getSuccess(), is(true));

            OkResponse ok = publish(client, note(listed, "GM", now()));
            assertThat(ok.getMessage(), ok.getSuccess(), is(true));
        }
    }
}
