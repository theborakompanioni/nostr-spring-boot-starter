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
import org.tbk.nostr.proto.Response;

import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.tbk.nostr.example.relay.NostrRelayNip62TestBase.*;

@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
                "server.request.header.forwarded.strategy=web-server",
                "org.tbk.nostr.relay.plugin.rate-limit.enabled=true",
                "org.tbk.nostr.relay.plugin.rate-limit.events-per-ip.per-minute=1",
                "org.tbk.nostr.relay.plugin.rate-limit.events-per-ip.burst=2",
                "org.tbk.nostr.relay.plugin.rate-limit.requests-per-ip.per-minute=1",
                "org.tbk.nostr.relay.plugin.rate-limit.requests-per-ip.burst=2"
        }
)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "sqlite-test"})
class NostrRelayPluginRateLimitTest {

    private static final String TOO_MANY_EVENTS = "rate-limited: too many events, slow down.";

    private static final String TOO_MANY_REQUESTS = "rate-limited: too many requests, slow down.";

    private static final AtomicInteger NEXT_ADDRESS = new AtomicInteger(1);

    @Autowired
    private RelayUri relayUri;

    // every test has addresses of its own: the limits are per address
    private static String newAddress() {
        return "203.0.113." + NEXT_ADDRESS.getAndIncrement();
    }

    private RawNostrClient connect(String address) {
        return RawNostrClient.connect(relayUri, Map.of("X-Forwarded-For", address));
    }

    private static OkResponse publishNote(RawNostrClient client) {
        return publish(client, note(SimpleSigner.random(), "GM", now()));
    }

    @Test
    void itShouldRefuseTooManyEvents() {
        String address = newAddress();
        try (RawNostrClient client = connect(address)) {
            assertThat(publishNote(client).getSuccess(), is(true));
            assertThat(publishNote(client).getSuccess(), is(true));

            Signer signer = SimpleSigner.random();
            Event event = note(signer, "too much", now());
            OkResponse refused = publish(client, event);
            assertThat(refused.getSuccess(), is(false));
            assertThat(refused.getMessage(), is(TOO_MANY_EVENTS));
            assertThat(refused.getEventId(), is(event.getId()));
        }

        try (RawNostrClient other = connect(newAddress())) {
            assertThat(publishNote(other).getSuccess(), is(true));
        }
    }

    @Test
    void itShouldRefuseTooManyRequests() {
        try (RawNostrClient client = connect(newAddress())) {
            client.send("[\"REQ\",\"sub1\",{\"limit\":0}]");
            assertThat(client.next(it -> it.hasEose() || it.hasClosed()).hasEose(), is(true));

            client.send("[\"COUNT\",\"sub2\",{\"kinds\":[1]}]");
            // the relay does not support COUNT, but answers: it is a request
            Response count = client.next(it -> it.hasCount() || it.hasClosed());
            assertThat(count.getClosed().getSubscriptionId(), is("sub2"));
            assertThat(count.getClosed().getMessage(), is("error: COUNT is not supported."));

            client.send("[\"REQ\",\"sub3\",{\"limit\":0}]");
            Response refused = client.next(it -> it.hasEose() || it.hasClosed());
            assertThat(refused.hasClosed(), is(true));
            assertThat(refused.getClosed().getSubscriptionId(), is("sub3"));
            assertThat(refused.getClosed().getMessage(), is(TOO_MANY_REQUESTS));
        }
    }

    @Test
    void itShouldCountAcrossConnections() {
        String address = newAddress();
        try (RawNostrClient client = connect(address)) {
            assertThat(publishNote(client).getSuccess(), is(true));
            assertThat(publishNote(client).getSuccess(), is(true));
        }

        try (RawNostrClient again = connect(address)) {
            OkResponse refused = publishNote(again);
            assertThat(refused.getSuccess(), is(false));
            assertThat(refused.getMessage(), is(TOO_MANY_EVENTS));
        }
    }

    @Test
    void itShouldLimitLocalhost() {
        try (RawNostrClient client = RawNostrClient.connect(relayUri)) {
            assertThat(publishNote(client).getSuccess(), is(true));
            assertThat(publishNote(client).getSuccess(), is(true));

            OkResponse refused = publishNote(client);
            assertThat(refused.getSuccess(), is(false));
            assertThat(refused.getMessage(), is(TOO_MANY_EVENTS));
        }
    }
}
