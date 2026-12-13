package org.tbk.nostr.store.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.flyway.autoconfigure.FlywayAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.testing.TestEvents;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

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
                    assertThat(jdbc.queryForObject("SELECT count(*) FROM event", Integer.class)).isEqualTo(1);
                });
    }

    @Test
    void itShouldCreateTheSchemaWithFlyway() {
        runner("flyway.db").withConfiguration(AutoConfigurations.of(FlywayAutoConfiguration.class))
                .withPropertyValues("org.tbk.nostr.store.client-mode=true")
                .run(context -> {
                    assertThat(context).hasSingleBean(EventStore.class);
                    JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
                    List<String> migrations = jdbc.queryForList("SELECT version || ' ' || description FROM flyway_schema_history", String.class);
                    assertThat(migrations).containsExactly("1 nostr store");
                    assertThat(jdbc.queryForObject("SELECT count(*) FROM event_relay", Integer.class)).isZero();
                });
    }

    @Test
    void itShouldLeaveTheSchemaAloneIfToldSo() {
        runner("never.db").withPropertyValues("org.tbk.nostr.store.initialize-schema=never")
                .run(context -> {
                    assertThat(context).hasSingleBean(EventStore.class);
                    JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
                    assertThat(jdbc.queryForList("SELECT name FROM sqlite_master WHERE name = 'event'")).isEmpty();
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
}
