package org.tbk.nostr.relay.plugin.pubkeyaccess.jdbc;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.relay.plugin.jdbc.PluginSchema;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class PostgresJdbcPubkeyAccessTest extends AbstractJdbcPubkeyAccessTest {
    // postgres:18.7-alpine3.25
    private static final PostgreSQLContainer CONTAINER = new PostgreSQLContainer("postgres@sha256:8b91ad9fee480dd9c050dd82285299bd6922db2a7cf19afb00fdb936ec561ce5");
    private static final AtomicInteger DATABASES = new AtomicInteger();

    static {
        CONTAINER.start();
    }

    @Override
    protected DataSource newDatabase() {
        String name = "pubkey_access_" + DATABASES.incrementAndGet();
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

    // the transaction holding the row may be the one that writes next: waiting for each other would never end
    @Test
    void itShouldWriteWhileAnotherWriteWaitsForARow() throws Exception {
        DataSource dataSource = newDatabase();
        PluginSchema.migrate(dataSource, "pubkey_access", JdbcPubkeyAccess.class);
        JdbcPubkeyAccess access = new JdbcPubkeyAccess(dataSource, Clock.systemUTC());
        XonlyPublicKey locked = SimpleSigner.random().getPublicKey();
        XonlyPublicKey other = SimpleSigner.random().getPublicKey();
        access.allow(locked, null);

        CompletableFuture<Void> waiting;
        try (Connection transaction = dataSource.getConnection(); Statement statement = transaction.createStatement()) {
            transaction.setAutoCommit(false);
            statement.execute("SELECT * FROM nostr_relay_plugin_pubkey_access FOR UPDATE");
            waiting = CompletableFuture.runAsync(() -> access.unallow(locked));
            awaitWaitingForLock(dataSource);

            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> access.allow(other, null));
            assertThat(access.isAllowed(other), is(true));
        }
        waiting.get(5, TimeUnit.SECONDS);
        assertThat(access.isAllowed(locked), is(false));
    }

    private static void awaitWaitingForLock(DataSource dataSource) throws Exception {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
                while (true) {
                    try (var rows = statement.executeQuery("SELECT 1 FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'")) {
                        if (rows.next()) {
                            return;
                        }
                    }
                    Thread.sleep(10);
                }
            });
        }
    }
}
