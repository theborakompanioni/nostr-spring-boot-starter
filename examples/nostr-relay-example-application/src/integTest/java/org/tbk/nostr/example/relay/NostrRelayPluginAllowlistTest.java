package org.tbk.nostr.example.relay;

import fr.acinq.bitcoin.XonlyPublicKey;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.identity.Identity;
import org.tbk.nostr.identity.Signer;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.persona.Persona;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.OkResponse;
import org.tbk.nostr.relay.plugin.allowlist.Allowlist;
import org.tbk.nostr.relay.plugin.allowlist.config.AllowlistPluginProperties;
import org.tbk.nostr.relay.plugin.allowlist.db.domain.AllowlistEntryService;
import org.tbk.nostr.template.NostrTemplate;
import org.tbk.nostr.util.MoreEvents;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.hamcrest.Matchers.notNullValue;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "plugin-allowlist-test", "query-stats-test"})
class NostrRelayPluginAllowlistTest {

    @Autowired
    private AllowlistPluginProperties allowlistPluginProperties;

    @Autowired
    private Allowlist allowlist;

    @Autowired
    private AllowlistEntryService allowlistEntryService;

    @Autowired
    private NostrTemplate nostrTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @BeforeEach
    public void beforeEach() {
        allowlistPluginProperties.getAllowed()
                .forEach(it -> allowlistEntryService.create(it));
    }

    @AfterEach
    public void afterEach() {
        allowlistPluginProperties.getAllowed()
                .forEach(it -> allowlistEntryService.remove(it));
    }

    @Test
    void contextLoads() {
        assertThat(allowlistPluginProperties, is(notNullValue()));
        assertThat(allowlist, is(notNullValue()));
    }

    @Test
    void itShouldVerifyAllowlistPropertyEntries() {
        List<XonlyPublicKey> allowed = allowlistPluginProperties.getAllowed();

        Stream.of(0, 1, 2)
                .map(it -> Persona.alice().deriveAccount(it))
                .forEach(it -> {
                    assertThat("alice is allowed", allowed.contains(it.getPublicKey()), is(true));
                });

        Stream.of(0, 1, 2)
                .map(it -> Persona.bob().deriveAccount(it))
                .forEach(it -> {
                    assertThat("bob is not allowed", allowed.contains(it.getPublicKey()), is(false));
                });
    }

    @Test
    void itShouldDeclineEventFromPubkeyNotInAllowlist() {
        Signer signer = SimpleSigner.random();

        assertThat("sanity check", allowlist.isAllowed(signer.getPublicKey()), is(false));

        Event event = MoreEvents.createFinalizedTextNote(signer, "GM");

        OkResponse ok = nostrTemplate.send(event)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(ok.getEventId(), is(event.getId()));
        assertThat(ok.getMessage(), is("blocked: pubkey is not allowed."));
        assertThat(ok.getSuccess(), is(false));
    }

    @Test
    void itShouldAllowEventFromPubkeyInAllowlist() {
        Identity.Account alice0 = Persona.alice().deriveAccount(0);
        SimpleSigner signer = SimpleSigner.fromAccount(alice0);

        assertThat("sanity check", allowlist.isAllowed(signer.getPublicKey()), is(true));

        Event event = MoreEvents.createFinalizedTextNote(signer, "GM");

        OkResponse ok = nostrTemplate.send(event)
                .blockOptional(Duration.ofSeconds(5))
                .orElseThrow();

        assertThat(ok.getEventId(), is(event.getId()));
        assertThat(ok.getMessage(), is(""));
        assertThat(ok.getSuccess(), is(true));
    }

    private void insertExpiredEntry(XonlyPublicKey publicKey) {
        long nowMillis = Instant.now().toEpochMilli();
        jdbcTemplate.update("insert into plugin_allowlist_entry (id, pubkey, created_at, expires_at) values (?, ?, ?, ?)",
                UUID.randomUUID().toString(), publicKey.value.toHex(), nowMillis - 2_000, nowMillis - 1_000);
    }

    @Test
    void itShouldDeclinePubkeyWithExpiredEntry() {
        XonlyPublicKey publicKey = SimpleSigner.random().getPublicKey();
        insertExpiredEntry(publicKey);
        try {
            assertThat(allowlist.isAllowed(publicKey), is(false));
        } finally {
            allowlistEntryService.remove(publicKey);
        }
    }

    @Test
    void itShouldAllowPubkeyWithExpiredAndActiveEntry() {
        XonlyPublicKey publicKey = SimpleSigner.random().getPublicKey();
        insertExpiredEntry(publicKey);
        allowlistEntryService.create(publicKey);
        try {
            assertThat(allowlist.isAllowed(publicKey), is(true));
        } finally {
            allowlistEntryService.remove(publicKey);
        }
    }

    @Test
    void itShouldCheckAllowlistWithMinimalAmountOfStatements() {
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();

        statistics.clear();
        assertThat(allowlist.isAllowed(Persona.alice().deriveAccount(0).getPublicKey()), is(true));
        // no additional "count" query
        assertThat(statistics.getPrepareStatementCount(), is(1L));

        statistics.clear();
        assertThat(allowlist.isAllowed(SimpleSigner.random().getPublicKey()), is(false));
        // lookup + check if allowlist has any entries
        assertThat(statistics.getPrepareStatementCount(), is(2L));
    }
}
