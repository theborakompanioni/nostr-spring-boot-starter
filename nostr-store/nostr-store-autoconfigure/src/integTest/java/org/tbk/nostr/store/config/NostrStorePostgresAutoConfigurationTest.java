package org.tbk.nostr.store.config;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.postgresql.ds.PGSimpleDataSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.postgres.PostgresEventStore;
import org.tbk.nostr.store.postgres.PostgresListenerConnections;
import org.tbk.nostr.store.postgres.PostgresStoreSettings;
import org.tbk.nostr.store.testing.TestEvents;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class NostrStorePostgresAutoConfigurationTest {
    // postgres:18.7-alpine3.25
    private static final PostgreSQLContainer CONTAINER = new PostgreSQLContainer("postgres@sha256:8b91ad9fee480dd9c050dd82285299bd6922db2a7cf19afb00fdb936ec561ce5");

    static {
        CONTAINER.start();
    }

    private static void ingestAndQuery(EventStore store) {
        assertThat(store.ingest(TestEvents.event(TestEvents.pubkey(), 1, 100, "x")).isStored()).isTrue();
        assertThat(store.query(TestEvents.filter().setAuthors(TestEvents.ids()).build())).isEmpty();
        assertThat(store.query(TestEvents.filter().build())).isNotEmpty();
    }

    private static void awaitListener(EventStore store) throws InterruptedException {
        PostgresEventStore postgres = (PostgresEventStore) store;
        for (int i = 0; i < 100 && postgres.liveDelivery().backendPid() == 0; i++) {
            Thread.sleep(100);
        }
        assertThat(postgres.liveDelivery().backendPid()).isNotZero();
    }

    private static int awaitListenerOtherThan(EventStore store, int pid) throws InterruptedException {
        PostgresEventStore postgres = (PostgresEventStore) store;
        for (int i = 0; i < 300 && (postgres.liveDelivery().backendPid() == 0 || postgres.liveDelivery().backendPid() == pid); i++) {
            Thread.sleep(100);
        }
        assertThat(postgres.liveDelivery().backendPid()).isNotZero().isNotEqualTo(pid);
        return postgres.liveDelivery().backendPid();
    }

    /**
     * @return the url of a new database
     */
    private static String createDatabase(String name, String... sql) throws SQLException {
        execute(CONTAINER.getJdbcUrl(), "CREATE DATABASE " + name);
        String url = "jdbc:postgresql://%s:%d/%s".formatted(CONTAINER.getHost(), CONTAINER.getMappedPort(5432), name);
        execute(url, sql);
        return url;
    }

    private static void execute(String url, String... sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(url, CONTAINER.getUsername(), CONTAINER.getPassword());
             Statement statement = connection.createStatement()) {
            for (String it : sql) {
                statement.execute(it);
            }
        }
    }

    private static String query(String url, String sql) throws SQLException {
        try (Connection connection = DriverManager.getConnection(url, CONTAINER.getUsername(), CONTAINER.getPassword());
             Statement statement = connection.createStatement();
             ResultSet rows = statement.executeQuery(sql)) {
            return rows.next() ? rows.getString(1) : null;
        }
    }

    private static HikariDataSource pool() {
        HikariDataSource pool = new HikariDataSource();
        pool.setMaximumPoolSize(2);
        pool.setUsername(CONTAINER.getUsername());
        pool.setPassword(CONTAINER.getPassword());
        return pool;
    }

    @Test
    void itShouldPassItsPropertiesOnToTheStore() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, NostrStoreAutoConfiguration.class))
                .withPropertyValues(
                        "spring.datasource.url=" + CONTAINER.getJdbcUrl(),
                        "spring.datasource.username=" + CONTAINER.getUsername(),
                        "spring.datasource.password=" + CONTAINER.getPassword());

        runner.run(context -> assertThat(context.getBean(PostgresStoreSettings.class)).isEqualTo(PostgresStoreSettings.defaults()));
        runner.withPropertyValues("org.tbk.nostr.store.postgres.live-delivery=false", "org.tbk.nostr.store.postgres.catch-up-window=5")
                .run(context -> {
                    assertThat(context.getBean(PostgresStoreSettings.class))
                            .isEqualTo(PostgresStoreSettings.defaults().withLiveDelivery(false).withCatchUpWindow(5));
                    assertThat(((PostgresEventStore) context.getBean(EventStore.class)).liveDelivery()).isNull();
                });
    }

    @Test
    void itShouldUseTheUrlProperty() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, NostrStoreAutoConfiguration.class))
                .withPropertyValues(
                        "spring.datasource.url=" + CONTAINER.getJdbcUrl(),
                        "spring.datasource.username=" + CONTAINER.getUsername(),
                        "spring.datasource.password=" + CONTAINER.getPassword())
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(EventStore.class);
                    ingestAndQuery(context.getBean(EventStore.class));
                });
    }

    // the connection listening for events of other processes comes from the datasource
    @Test
    void itShouldUseADataSourceWithoutTheUrlProperty() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(NostrStoreAutoConfiguration.class))
                .withBean(DataSource.class, () -> {
                    PGSimpleDataSource dataSource = new PGSimpleDataSource();
                    dataSource.setUrl(CONTAINER.getJdbcUrl());
                    dataSource.setUser(CONTAINER.getUsername());
                    dataSource.setPassword(CONTAINER.getPassword());
                    return dataSource;
                })
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(EventStore.class);
                    ingestAndQuery(context.getBean(EventStore.class));
                });
    }

    // the listener opens its own connection with the pool's settings, not with the url property
    @Test
    void itShouldNotListenOnAConnectionOfThePool() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, NostrStoreAutoConfiguration.class))
                .withPropertyValues("spring.datasource.url=jdbc:postgresql://localhost:1/elsewhere")
                .withBean(DataSource.class, () -> {
                    HikariDataSource pool = pool();
                    pool.setJdbcUrl(CONTAINER.getJdbcUrl());
                    return pool;
                })
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    awaitListener(context.getBean(EventStore.class));
                    assertThat(context.getBean(HikariDataSource.class).getHikariPoolMXBean().getActiveConnections()).isZero();
                });
    }

    @Test
    void itShouldListenOnTheDataSourceOfThePool() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(NostrStoreAutoConfiguration.class))
                .withBean(DataSource.class, () -> {
                    PGSimpleDataSource unpooled = new PGSimpleDataSource();
                    unpooled.setUrl(CONTAINER.getJdbcUrl());
                    unpooled.setUser(CONTAINER.getUsername());
                    unpooled.setPassword(CONTAINER.getPassword());
                    HikariDataSource pool = pool();
                    pool.setDataSource(unpooled);
                    return pool;
                })
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    awaitListener(context.getBean(EventStore.class));
                    assertThat(context.getBean(HikariDataSource.class).getHikariPoolMXBean().getActiveConnections()).isZero();
                });
    }

    @Test
    void itShouldListenWithTheSettingsOfThePool() throws Exception {
        String url = createDatabase("pool_settings", "CREATE SCHEMA relay");

        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(NostrStoreAutoConfiguration.class))
                .withBean(DataSource.class, () -> {
                    HikariDataSource pool = pool();
                    pool.setJdbcUrl(url);
                    pool.setSchema("relay");
                    pool.addDataSourceProperty("ApplicationName", "relay-settings");
                    return pool;
                })
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    // the tables are in the schema of the pool only
                    assertThat(query(url, "SELECT string_agg(schemaname, ',') FROM pg_tables WHERE tablename = 'nostr_store_event'")).isEqualTo("relay");
                    int pid = awaitListenerOtherThan(context.getBean(EventStore.class), 0);
                    assertThat(query(url, "SELECT application_name FROM pg_stat_activity WHERE pid = " + pid)).isEqualTo("relay-settings");
                });

        // the listener's connection is closed with the store
        String open = null;
        for (int i = 0; i < 50 && !"0".equals(open); i++) {
            Thread.sleep(100);
            open = query(url, "SELECT count(*) FROM pg_stat_activity WHERE application_name = 'relay-settings'");
        }
        assertThat(open).isEqualTo("0");
    }

    // e.g. to listen beside a transaction-mode pooler
    @Test
    void itShouldListenOnTheConnectionsOfTheApplication() {
        AtomicInteger opened = new AtomicInteger();

        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(NostrStoreAutoConfiguration.class))
                .withBean(DataSource.class, () -> {
                    HikariDataSource pool = pool();
                    pool.setJdbcUrl(CONTAINER.getJdbcUrl());
                    return pool;
                })
                .withBean(PostgresListenerConnections.class, () -> () -> {
                    opened.incrementAndGet();
                    return DriverManager.getConnection(CONTAINER.getJdbcUrl(), CONTAINER.getUsername(), CONTAINER.getPassword());
                })
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    awaitListener(context.getBean(EventStore.class));
                    assertThat(opened).hasValue(1);
                });
    }

    @Test
    void itShouldListenWithTheCurrentCredentialsOfThePool() throws Exception {
        String url = createDatabase("rotating_credentials");
        execute(url, "CREATE ROLE rotating LOGIN PASSWORD 'first'", "ALTER DATABASE rotating_credentials OWNER TO rotating");

        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(NostrStoreAutoConfiguration.class))
                .withBean(DataSource.class, () -> {
                    HikariDataSource pool = new HikariDataSource();
                    pool.setMaximumPoolSize(2);
                    pool.setJdbcUrl(url);
                    pool.setUsername("rotating");
                    pool.setPassword("first");
                    return pool;
                })
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    int pid = awaitListenerOtherThan(context.getBean(EventStore.class), 0);

                    execute(url, "ALTER ROLE rotating PASSWORD 'second'");
                    context.getBean(HikariDataSource.class).getHikariConfigMXBean().setPassword("second");
                    execute(url, "SELECT pg_terminate_backend(" + pid + ")");

                    awaitListenerOtherThan(context.getBean(EventStore.class), pid);
                });
    }
}
