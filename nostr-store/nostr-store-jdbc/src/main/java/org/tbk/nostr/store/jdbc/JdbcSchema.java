package org.tbk.nostr.store.jdbc;

import org.tbk.nostr.store.spi.StoreDialect;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Creates the schema of a store.
 */
public final class JdbcSchema {

    private JdbcSchema() {
        throw new UnsupportedOperationException();
    }

    /**
     * Runs the statements of {@link StoreDialect#schema(boolean)}.
     */
    public static void create(Connection connection, StoreDialect dialect, boolean clientMode) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            for (String sql : dialect.schema(clientMode)) {
                statement.execute(sql);
            }
        }
    }

    /**
     * Creates the schema unless the {@code event} table exists.
     *
     * @return {@code true} if the schema has been created
     */
    public static boolean createIfMissing(Connection connection, StoreDialect dialect, boolean clientMode) throws SQLException {
        try (ResultSet tables = connection.getMetaData().getTables(null, null, "event", new String[]{"TABLE"})) {
            if (tables.next()) {
                return false;
            }
        }
        create(connection, dialect, clientMode);
        return true;
    }
}
