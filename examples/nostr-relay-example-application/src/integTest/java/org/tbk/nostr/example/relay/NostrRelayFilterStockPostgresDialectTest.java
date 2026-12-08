package org.tbk.nostr.example.relay;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.tbk.nostr.template.NostrTemplate;

/**
 * Tag queries must work with hibernate's default postgres dialect (not only {@code CustomPostgresDialect}).
 */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.jpa.properties.hibernate.dialect=org.hibernate.dialect.PostgreSQLDialect"
)
@ContextConfiguration(classes = NostrRelayTestConfig.class)
@ActiveProfiles({"test"})
class NostrRelayFilterStockPostgresDialectTest {

    @Autowired
    private NostrTemplate nostrTemplate;

    @Test
    void itShouldCombineMultipleTagFiltersWithAnd() {
        NostrRelayFilterTestBase.itShouldCombineMultipleTagFiltersWithAnd(nostrTemplate);
    }

    @Test
    void itShouldReturnEventsMatchingMultipleTagValuesOnlyOnce() {
        NostrRelayFilterTestBase.itShouldReturnEventsMatchingMultipleTagValuesOnlyOnce(nostrTemplate);
    }
}
