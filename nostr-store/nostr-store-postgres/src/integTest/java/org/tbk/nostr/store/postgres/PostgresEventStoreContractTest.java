package org.tbk.nostr.store.postgres;

import org.tbk.nostr.store.testing.AbstractEventStoreContractTest;
import org.tbk.nostr.store.testing.StoreTestSupport;

class PostgresEventStoreContractTest extends AbstractEventStoreContractTest {
    private final PostgresTestSupport support = new PostgresTestSupport();

    @Override
    protected StoreTestSupport support() {
        return support;
    }
}
