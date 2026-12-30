package org.tbk.nostr.relay.plugin.jdbc;

import org.springframework.jdbc.core.JdbcOperations;
import org.tbk.nostr.relay.plugin.Experimental;

import javax.sql.DataSource;
import java.util.function.Function;

/**
 * Reads tables of plugins without waiting for the writes of others. Writes use the application's datasource.
 */
@Experimental
public interface PluginReads {

    /**
     * Reads through the datasource, without connections of its own.
     */
    static PluginReads of(DataSource dataSource) {
        return JdbcPluginReads.of(dataSource);
    }

    /**
     * Runs a query, or several on the same connection. Within a transaction of the application's datasource, this is the
     * connection of the transaction. Otherwise, only what is committed is visible.
     *
     * <p>Keep it short: other plugins wait for the same connections. Queries are stopped after 5 seconds on postgres, but
     * not on sqlite.
     *
     * @param query must not keep the given operations
     */
    <T> T read(Function<JdbcOperations, T> query);
}
