package org.tbk.nostr.store.postgres;

import org.tbk.nostr.store.testing.AbstractWriteRaceTest;
import org.tbk.nostr.store.testing.StoreTestSupport;

class PostgresWriteRaceTest extends AbstractWriteRaceTest {
    private final PostgresTestSupport support = new PostgresTestSupport();

    @Override
    protected StoreTestSupport support() {
        return support;
    }
}
