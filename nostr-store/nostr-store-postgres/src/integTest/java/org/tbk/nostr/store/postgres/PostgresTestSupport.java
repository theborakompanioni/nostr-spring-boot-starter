package org.tbk.nostr.store.postgres;

import org.testcontainers.postgresql.PostgreSQLContainer;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.testing.StoreTestSupport;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * One container for all tests, a new database per store.
 */
final class PostgresTestSupport implements StoreTestSupport {
    // postgres:18.7-alpine3.25
    private static final PostgreSQLContainer CONTAINER = new PostgreSQLContainer("postgres@sha256:8b91ad9fee480dd9c050dd82285299bd6922db2a7cf19afb00fdb936ec561ce5");
    private static final AtomicInteger DATABASES = new AtomicInteger();

    static {
        CONTAINER.start();
    }

    private String url;

    String url() {
        return url;
    }

    javax.sql.DataSource dataSource() {
        org.postgresql.ds.PGSimpleDataSource dataSource = new org.postgresql.ds.PGSimpleDataSource();
        dataSource.setUrl(url);
        dataSource.setUser(CONTAINER.getUsername());
        dataSource.setPassword(CONTAINER.getPassword());
        return dataSource;
    }

    Connection connect() throws SQLException {
        return DriverManager.getConnection(url, CONTAINER.getUsername(), CONTAINER.getPassword());
    }

    void createDatabase() {
        String name = "store_" + DATABASES.incrementAndGet();
        try (Connection connection = DriverManager.getConnection(CONTAINER.getJdbcUrl(), CONTAINER.getUsername(), CONTAINER.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        url = "jdbc:postgresql://%s:%d/%s".formatted(CONTAINER.getHost(), CONTAINER.getMappedPort(5432), name);
    }

    @Override
    public EventStore open(StoreConfig config) {
        createDatabase();
        return openSameDatabase(config, PostgresStoreSettings.defaults());
    }

    PostgresEventStore openSameDatabase(StoreConfig config, PostgresStoreSettings settings) {
        return PostgresEventStores.open(url, CONTAINER.getUsername(), CONTAINER.getPassword(), config, settings);
    }

    @Override
    public EventStore reopen(StoreConfig config) {
        return openSameDatabase(config, PostgresStoreSettings.defaults());
    }

    @Override
    public void execute(String sql) {
        try (Connection connection = connect();
             Statement statement = connection.createStatement()) {
            statement.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    public void refuseTagsOfKind(int kind) {
        execute("CREATE FUNCTION refuse_tags() RETURNS trigger AS $$ BEGIN RAISE EXCEPTION 'refused'; END $$ LANGUAGE plpgsql");
        execute("CREATE TRIGGER refuse_tags BEFORE INSERT ON nostr_store_event_tag FOR EACH ROW WHEN (NEW.kind = " + kind
                + ") EXECUTE FUNCTION refuse_tags()");
    }

    @Override
    public long countRows(String table) {
        try (Connection connection = connect();
             Statement statement = connection.createStatement();
             ResultSet count = statement.executeQuery("SELECT count(*) FROM " + table)) {
            return count.next() ? count.getLong(1) : 0;
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }
}
