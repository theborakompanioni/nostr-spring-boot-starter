package org.tbk.nostr.store.config;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.sqlite.SqliteEventStores;
import org.tbk.nostr.store.testing.TestEvents;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class NostrStoreAutoConfigurationTest {

    @TempDir
    Path directory;

    private ApplicationContextRunner runner(String file) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, NostrStoreAutoConfiguration.class))
                .withPropertyValues(
                        "spring.datasource.url=jdbc:sqlite:" + directory.resolve(file) + "?journal_mode=WAL&page_size=8192",
                        "spring.datasource.hikari.maximum-pool-size=1");
    }

    @Test
    void itShouldCreateTheStoreAndItsSchema() {
        runner("plain.db").withPropertyValues("org.tbk.nostr.store.max-limit=7", "org.tbk.nostr.store.sqlite.reader-pool-size=2",
                        "org.tbk.nostr.store.delete-chunk-size=5")
                .run(context -> {
                    assertThat(context).hasSingleBean(EventStore.class);
                    assertThat(context.getBean(StoreConfig.class).maxLimit()).isEqualTo(7);
                    assertThat(context.getBean(StoreConfig.class).deleteChunkSize()).isEqualTo(5);

                    EventStore store = context.getBean(EventStore.class);
                    Event event = TestEvents.event(TestEvents.pubkey(), 1, 100, "x");
                    assertThat(store.ingest(event).isStored()).isTrue();
                    assertThat(store.query(TestEvents.filter().build())).hasSize(1);

                    JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
                    assertThat(jdbc.queryForObject("PRAGMA page_size", Integer.class)).isEqualTo(8192);
                    assertThat(jdbc.queryForObject("SELECT count(*) FROM nostr_store_event", Integer.class)).isEqualTo(1);
                });
    }

    @Test
    void itShouldPassItsPropertiesOnToTheStore() {
        runner("defaults.db").run(context -> assertThat(context.getBean(StoreConfig.class))
                .usingRecursiveComparison().ignoringFields("clock").isEqualTo(StoreConfig.defaults()));

        runner("properties.db").withPropertyValues(
                        "org.tbk.nostr.store.initialize-schema=false",
                        "org.tbk.nostr.store.apply-vanish-requests=false",
                        "org.tbk.nostr.store.verify-id=false",
                        "org.tbk.nostr.store.deletion-requests-expire=false",
                        "org.tbk.nostr.store.strict-tie-order=true",
                        "org.tbk.nostr.store.max-limit=70",
                        "org.tbk.nostr.store.default-limit=7",
                        "org.tbk.nostr.store.max-ranges=17",
                        "org.tbk.nostr.store.query-timeout=1500ms",
                        "org.tbk.nostr.store.delete-chunk-size=5")
                .run(context -> assertThat(context.getBean(StoreConfig.class))
                        .usingRecursiveComparison().ignoringFields("clock").isEqualTo(StoreConfig.builder()
                                .initializeSchema(false)
                                .applyVanishRequests(false)
                                .verifyId(false)
                                .deletionRequestsExpire(false)
                                .strictTieOrder(true)
                                .maxLimit(70)
                                .defaultLimit(7)
                                .maxRanges(17)
                                .queryTimeoutMs(1_500)
                                .deleteChunkSize(5)
                                .build()));
    }

    @Test
    void itShouldMigrateAfterTheApplicationsFlyway() {
        runner("app.db").withConfiguration(AutoConfigurations.of(FlywayAutoConfiguration.class))
                .withPropertyValues("spring.flyway.locations=classpath:db/test-app")
                .run(context -> {
                    assertThat(context).hasSingleBean(EventStore.class);
                    JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
                    assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success = 1", String.class)).containsExactly("1");
                    assertThat(jdbc.queryForList("SELECT version FROM nostr_store_schema_history WHERE success = 1", String.class)).containsExactly("0", "1");
                    assertThat(jdbc.queryForObject("SELECT count(*) FROM app_note", Integer.class)).isZero();
                });
    }

    @Test
    void itShouldMigrateIfTheApplicationsFlywayIsOff() {
        runner("off.db").withConfiguration(AutoConfigurations.of(FlywayAutoConfiguration.class))
                .withPropertyValues("spring.flyway.enabled=false")
                .run(context -> {
                    assertThat(context).hasSingleBean(EventStore.class);
                    JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
                    assertThat(jdbc.queryForList("SELECT version FROM nostr_store_schema_history", String.class)).containsExactly("1");
                });
    }

    @Test
    void itShouldLeaveTheSchemaAloneIfToldSo() {
        runner("never.db").withPropertyValues("org.tbk.nostr.store.initialize-schema=false")
                .run(context -> {
                    assertThat(context).hasSingleBean(EventStore.class);
                    JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
                    assertThat(jdbc.queryForList("SELECT name FROM sqlite_master WHERE name IN ('nostr_store_event', 'nostr_store_schema_history')")).isEmpty();
                });
    }

    @Test
    void itShouldRefuseSeveralWriters() {
        runner("writers.db").withPropertyValues("spring.datasource.hikari.maximum-pool-size=2")
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause().hasMessageContaining("single writer"));
    }

    @Test
    void itShouldBackOff() {
        runner("disabled.db").withPropertyValues("org.tbk.nostr.store.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(EventStore.class));
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(NostrStoreAutoConfiguration.class))
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(EventStore.class));
    }

    @Test
    void itShouldUseADataSourceWithoutTheUrlProperty() {
        String url = "jdbc:sqlite:" + directory.resolve("own.db") + "?journal_mode=WAL";
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(NostrStoreAutoConfiguration.class))
                .withBean(DataSource.class, () -> {
                    HikariDataSource dataSource = new HikariDataSource();
                    dataSource.setJdbcUrl(url);
                    dataSource.setMaximumPoolSize(1);
                    return dataSource;
                })
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(EventStore.class);
                    EventStore store = context.getBean(EventStore.class);
                    assertThat(store.ingest(TestEvents.event(TestEvents.pubkey(), 1, 100, "x")).isStored()).isTrue();
                    assertThat(store.query(TestEvents.filter().build())).hasSize(1);
                });
    }

    @Test
    void itShouldRefuseAnUnsupportedDatabase() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(NostrStoreAutoConfiguration.class))
                .withBean(DataSource.class, () -> {
                    DataSource dataSource = mock(DataSource.class, RETURNS_DEEP_STUBS);
                    try {
                        when(dataSource.getConnection().getMetaData().getDatabaseProductName()).thenReturn("H2");
                    } catch (SQLException e) {
                        throw new IllegalStateException(e);
                    }
                    return dataSource;
                })
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessage("The nostr store supports postgres and sqlite, not: H2"));
    }

    @Test
    void itShouldExplainAMissingEngineModule() {
        runner("module.db").withClassLoader(new FilteredClassLoader(SqliteEventStores.class))
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause()
                        .hasMessage("The nostr store needs the module nostr-store-sqlite for SQLite"));
    }
}
