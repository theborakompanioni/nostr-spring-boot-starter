package org.tbk.nostr.store.sqlite;

import org.tbk.nostr.store.testing.AbstractWriteRaceTest;
import org.tbk.nostr.store.testing.StoreTestSupport;

class SqliteWriteRaceTest extends AbstractWriteRaceTest {
    private final SqliteTestSupport support = new SqliteTestSupport();

    @Override
    protected StoreTestSupport support() {
        return support;
    }
}
