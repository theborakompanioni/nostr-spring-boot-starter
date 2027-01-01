package org.tbk.nostr.store.config;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.IngestResult;
import org.tbk.nostr.store.testing.TestEvents;

import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The store within transactions of the application, on the application's database.
 */
@Timeout(60)
class StoreTransactionTest {

    @TempDir
    Path directory;

    private interface Scenario {
        void run(App app) throws Exception;
    }

    private record App(EventStore store, JdbcTemplate jdbc, TransactionTemplate transaction, HikariDataSource pool, List<Integer> published) {

        int events() {
            return store.query(TestEvents.filter().build()).size();
        }

        int notes() {
            return jdbc.queryForObject("SELECT count(*) FROM note", Integer.class);
        }

        void note() {
            jdbc.update("INSERT INTO note VALUES (1)");
        }

        IngestResult ingest(int createdAt) {
            return store.ingest(event(createdAt));
        }

        TransactionTemplate with(int propagation) {
            TransactionTemplate template = new TransactionTemplate(transaction.getTransactionManager());
            template.setPropagationBehavior(propagation);
            return template;
        }
    }

    private static Event event(int createdAt) {
        return TestEvents.event(TestEvents.pubkey(), 1, createdAt, "x");
    }

    private void run(int poolSize, Scenario scenario, String... properties) {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class,
                        DataSourceTransactionManagerAutoConfiguration.class, NostrStoreAutoConfiguration.class))
                .withPropertyValues(
                        "spring.datasource.url=jdbc:sqlite:" + directory.resolve("app.db") + "?journal_mode=WAL",
                        "spring.datasource.hikari.maximum-pool-size=" + poolSize)
                .withPropertyValues(properties)
                .run(context -> {
                    JdbcTemplate jdbc = new JdbcTemplate(context.getBean(HikariDataSource.class));
                    jdbc.execute("CREATE TABLE IF NOT EXISTS note (x INTEGER)");
                    EventStore store = context.getBean(EventStore.class);
                    List<Integer> published = new CopyOnWriteArrayList<>();
                    store.addListener((event, local) -> published.add((int) event.createdAt()));
                    scenario.run(new App(store, jdbc, new TransactionTemplate(context.getBean(PlatformTransactionManager.class)),
                            context.getBean(HikariDataSource.class), published));
                });
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 5})
    void itShouldCommitWithTheTransaction(int poolSize) {
        run(poolSize, app -> {
            app.transaction().executeWithoutResult(status -> {
                app.note();
                assertThat(app.ingest(1).isStored()).isTrue();
                assertThat(app.events()).isEqualTo(1);
                assertThat(app.published()).isEmpty();
            });
            assertThat(app.published()).containsExactly(1);
            assertThat(app.events()).isEqualTo(1);
            assertThat(app.notes()).isEqualTo(1);
        });
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 5})
    void itShouldRollBackWithTheTransaction(int poolSize) {
        run(poolSize, app -> {
            app.transaction().executeWithoutResult(status -> {
                app.note();
                app.ingest(1);
                app.store().ingest(TestEvents.event(TestEvents.pubkey(), 20_001, 2, "ephemeral"));
                status.setRollbackOnly();
            });
            assertThat(app.published()).isEmpty();
            assertThat(app.events()).isZero();
            assertThat(app.notes()).isZero();

            // the connection is usable again
            app.ingest(3);
            assertThat(app.published()).containsExactly(3);
        });
    }

    @Test
    void itShouldForgetWhatANestedTransactionRolledBack() {
        run(1, app -> {
            app.transaction().executeWithoutResult(status -> {
                app.ingest(1);
                app.with(TransactionDefinition.PROPAGATION_NESTED).executeWithoutResult(nested -> {
                    app.ingest(2);
                    nested.setRollbackOnly();
                });
                app.ingest(3);
            });
            assertThat(app.published()).containsExactly(1, 3);
            assertThat(app.events()).isEqualTo(2);

            app.published().clear();
            app.transaction().executeWithoutResult(status -> app.with(TransactionDefinition.PROPAGATION_NESTED).executeWithoutResult(nested -> {
                app.ingest(4);
                nested.setRollbackOnly();
            }));
            assertThat(app.published()).isEmpty();
            assertThat(app.events()).isEqualTo(2);
        });
    }

    @Test
    void itShouldKeepWhatAnInnerTransactionCommitted() {
        run(5, app -> {
            app.transaction().executeWithoutResult(status -> {
                app.with(TransactionDefinition.PROPAGATION_REQUIRES_NEW).executeWithoutResult(inner -> app.ingest(1));
                assertThat(app.published()).containsExactly(1);
                app.ingest(2);
                status.setRollbackOnly();
            });
            assertThat(app.published()).containsExactly(1);
            assertThat(app.events()).isEqualTo(1);
        });
    }

    @Test
    void itShouldNotVoidTheTransactionIfAnEventFails() {
        run(1, app -> {
            app.jdbc().execute("CREATE TRIGGER refuse BEFORE INSERT ON nostr_store_event WHEN NEW.created_at = 13 BEGIN SELECT RAISE(ABORT, 'refused'); END");
            app.transaction().executeWithoutResult(status -> {
                app.note();
                assertThat(app.ingest(13).status()).isEqualTo(IngestResult.Status.FAILED);
                app.ingest(1);
            });
            assertThat(app.published()).containsExactly(1);
            assertThat(app.notes()).isEqualTo(1);
        });
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 5})
    void itShouldStoreAfterTheCommit(int poolSize) {
        run(poolSize, app -> {
            app.transaction().executeWithoutResult(status -> {
                app.ingest(1);
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        app.ingest(2);
                    }

                    @Override
                    public void afterCompletion(int status) {
                        app.ingest(3);
                    }
                });
            });
            assertThat(app.events()).isEqualTo(3);
            assertThat(app.published()).containsExactlyInAnyOrder(1, 2, 3);

            app.published().clear();
            app.transaction().executeWithoutResult(status -> TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    app.ingest(4);
                }
            }));
            assertThat(app.events()).isEqualTo(4);
            assertThat(app.published()).containsExactly(4);
        });
    }

    // the only connection is bound to the thread, without a transaction
    @Test
    void itShouldUseTheConnectionOfTheThread() {
        run(1, app -> app.with(TransactionDefinition.PROPAGATION_SUPPORTS).executeWithoutResult(status -> {
            app.note();
            app.ingest(1);
            assertThat(app.published()).containsExactly(1);
            assertThat(app.events()).isEqualTo(1);
        }));
    }

    @Test
    void itShouldWorkWithAPoolThatDoesNotCommitByItself() {
        run(1, app -> {
            app.ingest(1);
            app.transaction().executeWithoutResult(status -> app.ingest(2));
            app.transaction().executeWithoutResult(status -> {
                app.ingest(3);
                status.setRollbackOnly();
            });
            assertThat(app.events()).isEqualTo(2);
            assertThat(app.published()).containsExactly(1, 2);
        }, "spring.datasource.hikari.auto-commit=false");
    }

    @Test
    void itShouldNotBelongToTransactionsOnOtherDatabases() {
        run(1, app -> {
            app.transaction().executeWithoutResult(status -> {
                app.note();
                app.ingest(1);
                assertThat(app.published()).containsExactly(1);
                status.setRollbackOnly();
            });
            assertThat(app.notes()).isZero();
            assertThat(app.events()).isEqualTo(1);
        }, "org.tbk.nostr.store.url=jdbc:sqlite:" + directory.resolve("own.db"));
    }

    @Test
    void itShouldStoreInTransactionsWhileOthersStore() {
        run(4, app -> {
            List<CompletableFuture<Void>> writers = List.of(
                    CompletableFuture.runAsync(() -> {
                        for (int i = 0; i < 100; i++) {
                            assertThat(app.ingest(1_000 + i).isStored()).isTrue();
                        }
                    }),
                    CompletableFuture.runAsync(() -> {
                        for (int i = 0; i < 100; i++) {
                            int createdAt = 2_000 + i;
                            app.transaction().executeWithoutResult(status -> assertThat(app.ingest(createdAt).isStored()).isTrue());
                        }
                    }));
            CompletableFuture.allOf(writers.toArray(CompletableFuture[]::new)).get(50, TimeUnit.SECONDS);
            assertThat(app.events()).isEqualTo(200);
            assertThat(app.published()).hasSize(200);
        });
    }
}
