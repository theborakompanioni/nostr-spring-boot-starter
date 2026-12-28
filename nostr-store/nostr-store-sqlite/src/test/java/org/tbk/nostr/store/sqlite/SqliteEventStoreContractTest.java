package org.tbk.nostr.store.sqlite;

import org.tbk.nostr.store.testing.AbstractEventStoreContractTest;
import org.tbk.nostr.store.testing.StoreTestSupport;

class SqliteEventStoreContractTest extends AbstractEventStoreContractTest {
    private final SqliteTestSupport support = new SqliteTestSupport();

    @Override
    protected StoreTestSupport support() {
        return support;
    }
}
