package org.tbk.nostr.store.spi;

/**
 * The connection the store talks to, instead of JDBC (which Android lacks).
 */
public interface StoreConnection {

    /**
     * Returns the statement for the given SQL, prepared once per connection.
     */
    StoreStatement prepare(String sql);

    /**
     * Executes a statement without parameters and result, e.g. a savepoint.
     */
    default void execute(String sql) {
        StoreStatement statement = prepare(sql);
        try {
            statement.execute();
        } finally {
            statement.reset();
        }
    }
}
