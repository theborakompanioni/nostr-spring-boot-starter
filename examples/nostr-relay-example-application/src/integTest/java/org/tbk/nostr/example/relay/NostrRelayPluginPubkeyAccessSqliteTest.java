package org.tbk.nostr.example.relay;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test", "sqlite-test", "plugin-pubkey-access-test"})
class NostrRelayPluginPubkeyAccessSqliteTest extends NostrRelayPluginPubkeyAccessTestBase {
}
