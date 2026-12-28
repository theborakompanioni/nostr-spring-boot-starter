package org.tbk.nostr.store.sqlite;

import org.tbk.nostr.store.testing.AbstractFilterConformanceTest;
import org.tbk.nostr.store.testing.StoreTestSupport;

class SqliteFilterConformanceTest extends AbstractFilterConformanceTest {
    private final SqliteTestSupport support = new SqliteTestSupport();

    @Override
    protected StoreTestSupport support() {
        return support;
    }
}
