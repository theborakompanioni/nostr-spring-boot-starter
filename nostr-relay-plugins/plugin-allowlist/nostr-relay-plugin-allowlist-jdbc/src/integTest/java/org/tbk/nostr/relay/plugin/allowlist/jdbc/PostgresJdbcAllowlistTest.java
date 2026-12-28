package org.tbk.nostr.relay.plugin.allowlist.jdbc;

import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;

class PostgresJdbcAllowlistTest extends AbstractJdbcAllowlistTest {
    private static final PostgreSQLContainer CONTAINER = new PostgreSQLContainer("postgres:18.1-alpine");
    private static final AtomicInteger DATABASES = new AtomicInteger();

    static {
        CONTAINER.start();
    }

    @Override
    protected DataSource newDatabase() {
        String name = "allowlist_" + DATABASES.incrementAndGet();
        try (Connection connection = DriverManager.getConnection(CONTAINER.getJdbcUrl(), CONTAINER.getUsername(), CONTAINER.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE DATABASE " + name);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
        PGSimpleDataSource dataSource = new PGSimpleDataSource();
        dataSource.setUrl("jdbc:postgresql://%s:%d/%s".formatted(CONTAINER.getHost(), CONTAINER.getMappedPort(5432), name));
        dataSource.setUser(CONTAINER.getUsername());
        dataSource.setPassword(CONTAINER.getPassword());
        return dataSource;
    }

    @Override
    protected String migrations() {
        return AllowlistSchema.POSTGRES;
    }
}
