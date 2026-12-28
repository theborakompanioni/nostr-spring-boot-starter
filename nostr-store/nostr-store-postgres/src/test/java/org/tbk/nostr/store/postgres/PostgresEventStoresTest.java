package org.tbk.nostr.store.postgres;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PostgresEventStoresTest {

    @Test
    void itShouldRoundTheQueryTimeoutUpToSeconds() {
        assertThat(PostgresEventStores.queryTimeoutSeconds(0)).isZero();
        // never to zero, which is no timeout
        assertThat(PostgresEventStores.queryTimeoutSeconds(1)).isEqualTo(1);
        assertThat(PostgresEventStores.queryTimeoutSeconds(500)).isEqualTo(1);
        assertThat(PostgresEventStores.queryTimeoutSeconds(1_000)).isEqualTo(1);
        assertThat(PostgresEventStores.queryTimeoutSeconds(1_001)).isEqualTo(2);
    }
}
