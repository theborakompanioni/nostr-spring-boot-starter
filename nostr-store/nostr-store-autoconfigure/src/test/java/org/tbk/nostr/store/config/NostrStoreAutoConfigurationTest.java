package org.tbk.nostr.store.config;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.assertj.AssertableApplicationContext;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.StoreException;
import org.tbk.nostr.store.sqlite.SqliteEventStores;
import org.tbk.nostr.store.testing.TestEvents;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

@ExtendWith(OutputCaptureExtension.class)
class NostrStoreAutoConfigurationTest {

    @TempDir
    Path directory;

    private ApplicationContextRunner runner(String file) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, NostrStoreAutoConfiguration.class))
                .withPropertyValues(
                        "spring.datasource.url=jdbc:sqlite:" + directory.resolve(file) + "?journal_mode=WAL",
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

    // as the readme says
    @Test
    void itShouldLetTheApplicationAdoptFlywayLater() {
        runner("later.db").run(context -> assertThat(context).hasSingleBean(EventStore.class));
        runner("later.db").withConfiguration(AutoConfigurations.of(FlywayAutoConfiguration.class))
                .withPropertyValues("spring.flyway.locations=classpath:db/test-app",
                        "spring.flyway.baseline-on-migrate=true", "spring.flyway.baseline-version=0")
                .run(context -> {
                    assertThat(context).hasNotFailed().hasSingleBean(EventStore.class);
                    JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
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
    void itShouldBackOff() {
        runner("disabled.db").withPropertyValues("org.tbk.nostr.store.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(EventStore.class));
        EventStore own = mock(EventStore.class);
        runner("own.db").withBean(EventStore.class, () -> own)
                .run(context -> assertThat(context.getBean(EventStore.class)).isSameAs(own));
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

    private static void assertWorks(EventStore store) {
        Event event = TestEvents.event(TestEvents.pubkey(), 1, 100, "x");
        assertThat(store.ingest(event).isStored()).isTrue();
        assertThat(store.query(TestEvents.filter().build())).hasSize(1);
    }

    private static void assertUnavailable(AssertableApplicationContext context, String... reasons) {
        assertThat(context).hasNotFailed().hasSingleBean(EventStore.class);
        EventStore store = context.getBean(EventStore.class);
        assertThat(store.appliesVanish()).isTrue();
        assertThatThrownBy(() -> store.query(TestEvents.filter().build()))
                .isInstanceOf(StoreException.class)
                .message().contains(reasons);
    }

    // --- a database of its own

    private ApplicationContextRunner ownDatabaseRunner(String file) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, NostrStoreAutoConfiguration.class))
                .withPropertyValues(
                        "spring.datasource.url=jdbc:h2:mem:" + UUID.randomUUID(),
                        "org.tbk.nostr.store.url=jdbc:sqlite:" + directory.resolve(file));
    }

    @Test
    void itShouldUseADatabaseOfItsOwn() {
        ownDatabaseRunner("separate.db").run(context -> {
            // the application does not see it
            assertThat(context).hasSingleBean(EventStore.class).hasSingleBean(DataSource.class);
            assertThat(context.getBean(HikariDataSource.class).getJdbcUrl()).startsWith("jdbc:h2:");
            assertWorks(context.getBean(EventStore.class));
            assertThat(new JdbcTemplate(context.getBean(DataSource.class))
                    .queryForList("SELECT table_name FROM information_schema.tables WHERE table_schema = 'PUBLIC'")).isEmpty();
        });
        assertThat(directory.resolve("separate.db")).exists();
    }

    @Test
    void itShouldUseADatabaseOfItsOwnWithoutADatabaseOfTheApplication() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(NostrStoreAutoConfiguration.class))
                .withPropertyValues("org.tbk.nostr.store.url=jdbc:sqlite::memory:")
                .run(context -> {
                    assertThat(context).hasNotFailed().doesNotHaveBean(DataSource.class);
                    assertWorks(context.getBean(EventStore.class));
                });
    }

    // --- choosing one of several

    @Test
    void itShouldNotChooseBetweenSeveralDatabases(CapturedOutput output) {
        ApplicationContextRunner runner = new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(NostrStoreAutoConfiguration.class))
                .withBean("orders", DataSource.class, () -> sqlite("orders.db", 1))
                .withBean("events", DataSource.class, () -> sqlite("events.db", 1));

        runner.run(context -> assertUnavailable(context, "several databases", "orders", "events",
                "org.tbk.nostr.store.data-source", "org.tbk.nostr.store.url"));

        runner.withPropertyValues("org.tbk.nostr.store.data-source=events").run(context -> {
            assertThat(output).contains("Nostr events are stored in the database of the application (SQLite, bean 'events').");
            assertWorks(context.getBean(EventStore.class));
            assertThat(new JdbcTemplate(context.getBean("events", DataSource.class))
                    .queryForObject("SELECT count(*) FROM nostr_store_event", Integer.class)).isEqualTo(1);
            assertThat(new JdbcTemplate(context.getBean("orders", DataSource.class))
                    .queryForList("SELECT name FROM sqlite_master")).isEmpty();
        });

        runner.withPropertyValues("org.tbk.nostr.store.data-source=event")
                .run(context -> assertUnavailable(context, "no DataSource bean 'event'", "events"));

        runner.withPropertyValues("org.tbk.nostr.store.data-source=events", "org.tbk.nostr.store.url=jdbc:sqlite::memory:")
                .run(context -> assertUnavailable(context, "not both"));
    }

    @Test
    void itShouldUseThePrimaryDatabase() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(NostrStoreAutoConfiguration.class))
                .withBean("orders", DataSource.class, () -> sqlite("other.db", 1))
                .withBean("events", DataSource.class, () -> sqlite("primary.db", 1), definition -> definition.setPrimary(true))
                .run(context -> {
                    assertWorks(context.getBean(EventStore.class));
                    assertThat(new JdbcTemplate(context.getBean("events", DataSource.class))
                            .queryForObject("SELECT count(*) FROM nostr_store_event", Integer.class)).isEqualTo(1);
                });
    }

    // --- only the store is affected

    @Test
    void itShouldStartWithoutADatabase() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(NostrStoreAutoConfiguration.class))
                .run(context -> assertUnavailable(context, "no database", "org.tbk.nostr.store.url"));
    }

    @Test
    void itShouldStartWithAnUnsupportedDatabase() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, NostrStoreAutoConfiguration.class))
                .withPropertyValues("spring.datasource.url=jdbc:h2:mem:" + UUID.randomUUID());

        runner.run(context -> {
            assertUnavailable(context, "supports postgres and sqlite, not H2", "org.tbk.nostr.store.url");
            assertThat(new JdbcTemplate(context.getBean(DataSource.class)).queryForObject("SELECT 1", Integer.class)).isEqualTo(1);
        });
        runner.withPropertyValues("org.tbk.nostr.store.fail-fast=true")
                .run(context -> assertThat(context).hasFailed().getFailure().rootCause().hasMessageContaining("not H2"));
        runner.withPropertyValues("org.tbk.nostr.store.url=jdbc:h2:mem:events")
                .run(context -> assertUnavailable(context, "must start with"));
    }

    @Test
    void itShouldStartIfItsDatabaseCannotBeOpened() {
        ApplicationContextRunner runner = ownDatabaseRunner("missing/directory/nostr.db?password=secret");
        runner.run(context -> {
            assertUnavailable(context, "org.tbk.nostr.store.url", "directory");
            assertThatThrownBy(() -> context.getBean(EventStore.class).query(TestEvents.filter().build()))
                    .message().doesNotContain("secret");
            assertThat(context.getBean(NostrStoreProperties.class).toString()).doesNotContain("secret");
        });
        runner.withPropertyValues("org.tbk.nostr.store.fail-fast=true").run(context -> assertThat(context).hasFailed());
    }

    @Test
    void itShouldAcceptAnyNameOfAFile() {
        ownDatabaseRunner("me@home.db").run(context -> assertWorks(context.getBean(EventStore.class)));
    }

    @Test
    void itShouldExplainAMissingEngineModule() {
        runner("module.db").withClassLoader(new FilteredClassLoader(SqliteEventStores.class))
                .run(context -> assertUnavailable(context, "The nostr store needs the module nostr-store-sqlite for SQLite"));
    }

    // --- pools of the application

    private HikariDataSource sqlite(String fileAndSettings, int poolSize) {
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setJdbcUrl("jdbc:sqlite:" + directory.resolve(fileAndSettings));
        dataSource.setMaximumPoolSize(poolSize);
        return dataSource;
    }

    @Test
    void itShouldShareAPoolOfAnySizeInAnyJournalMode() {
        for (String url : List.of("rollback.db", "wal.db?journal_mode=WAL")) {
            new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(NostrStoreAutoConfiguration.class))
                    .withBean(HikariDataSource.class, () -> sqlite(url, 5))
                    .run(context -> assertWorks(context.getBean(EventStore.class)));
        }
    }

    @Test
    void itShouldUseAnInMemoryDatabaseOfASingleConnection() {
        for (String url : List.of(":memory:", "file:shared?mode=memory&cache=shared")) {
            ApplicationContextRunner runner = new ApplicationContextRunner()
                    .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class, NostrStoreAutoConfiguration.class))
                    .withPropertyValues("spring.datasource.url=jdbc:sqlite:" + url);

            runner.run(context -> assertUnavailable(context, "maximum-pool-size"));
            runner.withPropertyValues("spring.datasource.type=" + SimpleDriverDataSource.class.getName())
                    .run(context -> assertUnavailable(context, "maximum-pool-size"));
            runner.withPropertyValues("spring.datasource.hikari.maximum-pool-size=1")
                    .run(context -> assertWorks(context.getBean(EventStore.class)));
        }
    }

    @Test
    void itShouldNotTouchPools() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(NostrStoreAutoConfiguration.class))
                .withBean("events", HikariDataSource.class, () -> sqlite("events.db?journal_mode=DELETE", 3), definition -> definition.setPrimary(true))
                .withBean("orders", HikariDataSource.class, () -> sqlite("untouched.db", 3))
                .run(context -> {
                    assertWorks(context.getBean(EventStore.class));
                    assertThat(context.getBean("orders", HikariDataSource.class).getConnectionInitSql()).isNull();
                    assertThat(context.getBean("events", HikariDataSource.class).getConnectionInitSql()).isNull();
                    assertThat(new JdbcTemplate(context.getBean("events", DataSource.class))
                            .queryForObject("PRAGMA journal_mode", String.class)).isEqualTo("delete");
                });
        assertThat(directory.resolve("untouched.db")).doesNotExist();
    }
}
