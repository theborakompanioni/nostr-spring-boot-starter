package org.tbk.nostr.store.config;

import org.tbk.nostr.store.EventStore;

import javax.sql.DataSource;
import java.sql.SQLException;

/**
 * Opens the store on one database engine.
 */
interface StoreEngine {

    /**
     * The engine as named by {@link java.sql.DatabaseMetaData#getDatabaseProductName()}.
     */
    String productName();

    /**
     * Opens the store on a datasource of the application.
     */
    EventStore open(DataSource dataSource) throws SQLException;

    /**
     * Opens the store on a database of its own.
     */
    EventStore open(String url, String username, String password);
}
