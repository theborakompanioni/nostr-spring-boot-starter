package org.tbk.nostr.store.internal;

import org.tbk.nostr.store.StoredEvent;
import org.tbk.nostr.store.spi.StoreStatement;

/**
 * Reads rows selected with {@link Sql#EVENT_COLUMNS}.
 */
public final class Rows {

    private Rows() {
        throw new UnsupportedOperationException();
    }

    public static StoredEvent event(StoreStatement statement) {
        return new StoredEvent(statement.getLong(1), statement.getBytes(2), statement.getBytes(3), statement.getLong(4),
                (int) statement.getLong(5), statement.getText(6), statement.getText(7), statement.getBytes(8),
                statement.isNull(9) ? null : statement.getLong(9));
    }
}
