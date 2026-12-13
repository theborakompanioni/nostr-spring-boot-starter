package org.tbk.nostr.store.postgres;

import org.tbk.nostr.store.testing.AbstractFilterConformanceTest;
import org.tbk.nostr.store.testing.StoreTestSupport;

class PostgresFilterConformanceTest extends AbstractFilterConformanceTest {
    private final PostgresTestSupport support = new PostgresTestSupport();

    @Override
    protected StoreTestSupport support() {
        return support;
    }
}
