package org.tbk.nostr.example.relay.db.migration.postgres;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Creates and drops indexes without blocking writes ({@code CONCURRENTLY}). Migrations using these methods must not
 * run in a transaction (see {@link org.flywaydb.core.api.migration.JavaMigration#canExecuteInTransaction()}).
 *
 * <p>A failed (or interrupted) concurrent index build leaves an INVALID index behind, which {@code IF NOT EXISTS}
 * would silently accept. Such leftovers are dropped first, so that a failed migration can be run again.
 *
 * <p>Note: If a non-transactional migration fails with an exception (e.g. a lock timeout), Flyway records it as failed
 * and refuses to start until {@code flyway repair} has been run. The migrations using this class are idempotent,
 * i.e. they can safely be run again after the repair.
 */
final class ConcurrentIndexes {

    private ConcurrentIndexes() {
        throw new UnsupportedOperationException();
    }

    /**
     * @param indexName  name of the index
     * @param definition the part following the index name, e.g. {@code "ON event (created_at)"}
     */
    static void create(Connection connection, String indexName, String definition) throws SQLException {
        requireIdentifier(indexName);
        if (isInvalid(connection, indexName)) {
            drop(connection, indexName);
        }
        execute(connection, "create index concurrently if not exists %s %s".formatted(indexName, definition));
    }

    static void drop(Connection connection, String indexName) throws SQLException {
        requireIdentifier(indexName);
        execute(connection, "drop index concurrently if exists %s".formatted(indexName));
    }

    static boolean isInvalid(Connection connection, String indexName) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "select i.indisvalid from pg_index i where i.indexrelid = to_regclass(?)")) {
            statement.setString(1, indexName);
            try (ResultSet resultSet = statement.executeQuery()) {
                return resultSet.next() && !resultSet.getBoolean(1);
            }
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private static void requireIdentifier(String indexName) {
        if (!indexName.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            throw new IllegalArgumentException("Invalid index name: " + indexName);
        }
    }
}
