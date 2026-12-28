package org.tbk.nostr.store.postgres;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.concurrent.Callable;

/**
 * Opens the connection that listens for the events of other processes. The connection stays open: it must not come
 * from the pool of the store, and not go through a transaction-mode pooler.
 */
@FunctionalInterface
public interface PostgresListenerConnections extends Callable<Connection> {

    @Override
    Connection call() throws SQLException;
}
