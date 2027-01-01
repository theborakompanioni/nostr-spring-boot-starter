package org.tbk.nostr.store.config;

import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.Entity;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import jakarta.persistence.Id;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.hibernate.autoconfigure.HibernateJpaAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.persistence.autoconfigure.EntityScan;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.orm.jpa.EntityManagerHolder;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.IngestResult;
import org.tbk.nostr.store.postgres.PostgresEventStore;
import org.tbk.nostr.store.testing.TestEvents;
import org.testcontainers.postgresql.PostgreSQLContainer;

import javax.sql.DataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The store shares the database of the application: its transactions and its pool.
 */
@Timeout(120)
@ExtendWith(OutputCaptureExtension.class)
class StorePostgresSharingTest {
    // postgres:18.7-alpine3.25
    private static final PostgreSQLContainer CONTAINER = new PostgreSQLContainer("postgres@sha256:8b91ad9fee480dd9c050dd82285299bd6922db2a7cf19afb00fdb936ec561ce5");
    private static final AtomicInteger DATABASES = new AtomicInteger();

    static {
        CONTAINER.start();
    }

    private static String createDatabase() {
        String name = "sharing_" + DATABASES.incrementAndGet();
        try (HikariDataSource admin = new HikariDataSource()) {
            admin.setJdbcUrl(CONTAINER.getJdbcUrl());
            admin.setUsername(CONTAINER.getUsername());
            admin.setPassword(CONTAINER.getPassword());
            new JdbcTemplate(admin).execute("CREATE DATABASE " + name);
        }
        return "jdbc:postgresql://%s:%d/%s".formatted(CONTAINER.getHost(), CONTAINER.getMappedPort(5432), name);
    }

    private static ApplicationContextRunner runner(int poolSize) {
        return new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class,
                        DataSourceTransactionManagerAutoConfiguration.class, NostrStoreAutoConfiguration.class))
                .withPropertyValues(
                        "spring.datasource.url=" + createDatabase(),
                        "spring.datasource.username=" + CONTAINER.getUsername(),
                        "spring.datasource.password=" + CONTAINER.getPassword(),
                        "spring.datasource.hikari.maximum-pool-size=" + poolSize,
                        "spring.datasource.hikari.connection-timeout=5000",
                        "org.tbk.nostr.store.fail-fast=true");
    }

    private static IngestResult ingest(EventStore store, int createdAt) {
        return store.ingest(TestEvents.event(TestEvents.pubkey(), 1, createdAt, "x"));
    }

    @Test
    void itShouldTakePartInTransactions() {
        runner(2).run(context -> {
            EventStore store = context.getBean(EventStore.class);
            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            jdbc.execute("CREATE TABLE note (x INTEGER)");
            jdbc.execute("ALTER TABLE nostr_store_event ADD CONSTRAINT refused CHECK (created_at <> 13)");
            TransactionTemplate transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            List<Long> published = new CopyOnWriteArrayList<>();
            store.addListener((event, local) -> published.add(event.createdAt()));

            transaction.executeWithoutResult(status -> {
                jdbc.update("INSERT INTO note VALUES (1)");
                assertThat(ingest(store, 1).isStored()).isTrue();
                status.setRollbackOnly();
            });
            assertThat(store.query(TestEvents.filter().build())).isEmpty();
            assertThat(published).isEmpty();

            transaction.executeWithoutResult(status -> {
                jdbc.update("INSERT INTO note VALUES (2)");
                // a failed statement would void the transaction
                assertThat(ingest(store, 13).status()).isEqualTo(IngestResult.Status.FAILED);
                assertThat(ingest(store, 2).isStored()).isTrue();
                assertThat(store.query(TestEvents.filter().build())).hasSize(1);
                assertThat(published).isEmpty();
            });
            assertThat(published).containsExactly(2L);
            assertThat(store.query(TestEvents.filter().build())).hasSize(1);
            assertThat(jdbc.queryForList("SELECT x FROM note", Integer.class)).containsExactly(2);
        });
    }

    @Entity(name = "note")
    static class Note {
        @Id
        int x;

        protected Note() {
        }

        Note(int x) {
            this.x = x;
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EntityScan(basePackageClasses = Note.class)
    static class Entities {
    }

    private static int idleInTransaction(JdbcTemplate jdbc) {
        return jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND state = 'idle in transaction'", Integer.class);
    }

    @Test
    void itShouldTakePartInTransactionsOfJpa() {
        for (boolean autoCommit : new boolean[]{true, false}) {
            runner(2).withConfiguration(AutoConfigurations.of(HibernateJpaAutoConfiguration.class))
                    .withUserConfiguration(Entities.class)
                    .withPropertyValues("spring.jpa.hibernate.ddl-auto=create", "spring.datasource.hikari.auto-commit=" + autoCommit)
                    .run(context -> {
                        assertThat(context).hasNotFailed().getBean(PlatformTransactionManager.class).isInstanceOf(JpaTransactionManager.class);
                        EventStore store = context.getBean(EventStore.class);
                        EntityManagerFactory entities = context.getBean(EntityManagerFactory.class);
                        EntityManager entityManager = SharedEntityManagerCreator.createSharedEntityManager(entities);
                        TransactionTemplate transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
                        List<Long> published = new CopyOnWriteArrayList<>();
                        store.addListener((event, local) -> published.add(event.createdAt()));

                        for (int i = 1; i <= 2; i++) {
                            int x = i;
                            transaction.executeWithoutResult(status -> {
                                entityManager.persist(new Note(x));
                                assertThat(ingest(store, x).isStored()).isTrue();
                                assertThat(published).isEmpty();
                                if (x == 1) {
                                    status.setRollbackOnly();
                                }
                            });
                        }
                        assertThat(published).containsExactly(2L);
                        assertThat(store.query(TestEvents.filter().build())).hasSize(1);
                        assertThat(entityManager.createQuery("SELECT n.x FROM note n", Integer.class).getResultList()).containsExactly(2);
                    });
        }
    }

    // as in web applications, by default: the entity manager of a request keeps its connection, also between transactions
    @Test
    void itShouldUseTheConnectionOfAnOpenEntityManagerInTransactions() {
        runner(1).withConfiguration(AutoConfigurations.of(HibernateJpaAutoConfiguration.class))
                .withUserConfiguration(Entities.class)
                .withPropertyValues("spring.jpa.hibernate.ddl-auto=create")
                .run(context -> {
                    EventStore store = context.getBean(EventStore.class);
                    EntityManagerFactory entities = context.getBean(EntityManagerFactory.class);
                    TransactionTemplate transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
                    EntityManager entityManager = entities.createEntityManager();
                    TransactionSynchronizationManager.bindResource(entities, new EntityManagerHolder(entityManager));
                    try {
                        transaction.executeWithoutResult(status -> entityManager.persist(new Note(1)));
                        assertThat(context.getBean(HikariDataSource.class).getHikariPoolMXBean().getActiveConnections()).isOne();
                        transaction.executeWithoutResult(status -> assertThat(ingest(store, 1).isStored()).isTrue());
                    } finally {
                        TransactionSynchronizationManager.unbindResource(entities);
                        entityManager.close();
                    }
                });
    }

    @Test
    void itShouldLeaveNoTransactionOpen() {
        runner(1).withPropertyValues("spring.datasource.hikari.auto-commit=false").run(context -> {
            EventStore store = context.getBean(EventStore.class);
            TransactionTemplate transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
            transaction.executeWithoutResult(status -> {
                ingest(store, 1);
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        assertThat(store.query(TestEvents.filter().build())).hasSize(1);
                    }
                });
            });
            try (HikariDataSource beside = new HikariDataSource()) {
                context.getBean(HikariDataSource.class).copyStateTo(beside);
                beside.setAutoCommit(true);
                assertThat(idleInTransaction(new JdbcTemplate(beside))).isZero();
            }
        });
    }

    @Test
    void itShouldLeaveConnectionsToTheApplication() {
        runner(4).run(context -> {
            EventStore store = context.getBean(EventStore.class);
            HikariDataSource pool = context.getBean(HikariDataSource.class);
            AtomicInteger most = new AtomicInteger();

            try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
                List<CompletableFuture<Void>> writers = new ArrayList<>();
                for (int i = 0; i < 300; i++) {
                    int createdAt = i;
                    writers.add(CompletableFuture.runAsync(() -> {
                        assertThat(ingest(store, createdAt).isStored()).isTrue();
                        most.accumulateAndGet(pool.getHikariPoolMXBean().getActiveConnections(), Math::max);
                    }, executor));
                }
                CompletableFuture.allOf(writers.toArray(CompletableFuture[]::new)).get(60, TimeUnit.SECONDS);
            }
            assertThat(most.get()).isLessThanOrEqualTo(2);
        });
    }

    @Test
    void itShouldWorkWithAPoolOfOneConnection() {
        runner(1).run(context -> {
            assertThat(context).hasNotFailed();
            assertThat(ingest(context.getBean(EventStore.class), 1).isStored()).isTrue();
        });
    }

    @Test
    void itShouldNotKeepAConnectionOfAnUnknownPool() {
        runner(4).withBean("unknown", DataSource.class, () -> {
            HikariDataSource pool = new HikariDataSource();
            pool.setJdbcUrl(CONTAINER.getJdbcUrl());
            pool.setUsername(CONTAINER.getUsername());
            pool.setPassword(CONTAINER.getPassword());
            return new DelegatingDataSource(pool) {
                @Override
                public boolean isWrapperFor(Class<?> iface) {
                    return false;
                }
            };
        }).run(context -> {
            PostgresEventStore store = (PostgresEventStore) context.getBean(EventStore.class);
            assertThat(store.liveDelivery()).isNull();
            assertThat(ingest(store, 1).isStored()).isTrue();
        });
    }

    @Test
    void itShouldUseADatabaseOfItsOwn() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(NostrStoreAutoConfiguration.class))
                .withPropertyValues(
                        "org.tbk.nostr.store.url=" + createDatabase(),
                        "org.tbk.nostr.store.username=" + CONTAINER.getUsername(),
                        "org.tbk.nostr.store.password=" + CONTAINER.getPassword(),
                        "org.tbk.nostr.store.max-connections=2")
                .run(context -> {
                    assertThat(context).hasNotFailed().doesNotHaveBean(DataSource.class);
                    EventStore store = context.getBean(EventStore.class);
                    assertThat(ingest(store, 1).isStored()).isTrue();
                    assertThat(store.query(TestEvents.filter().build())).hasSize(1);
                });
    }

    @Test
    void itShouldSayThatItNeedsHikari() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(NostrStoreAutoConfiguration.class))
                .withClassLoader(new FilteredClassLoader(HikariDataSource.class))
                .withPropertyValues("org.tbk.nostr.store.url=jdbc:postgresql://localhost:1/nostr")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThatThrownBy(() -> context.getBean(EventStore.class).query(TestEvents.filter().build())).hasMessageContaining("HikariCP");
                });
    }

    @Test
    void itShouldSayWhereThePasswordBelongsWithoutShowingIt(CapturedOutput output) {
        ApplicationContextRunner runner = new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(NostrStoreAutoConfiguration.class));
        for (String password : List.of("topsecret", "top/secret")) {
            ApplicationContextRunner own = runner.withPropertyValues("org.tbk.nostr.store.url=jdbc:postgresql://alice:%s@localhost:1/nostr".formatted(password));
            own.run(context -> assertThat(context).hasNotFailed());
            own.withPropertyValues("org.tbk.nostr.store.fail-fast=true").run(context -> assertThat(context).hasFailed()
                    .getFailure().hasStackTraceContaining("org.tbk.nostr.store.password").satisfies(it -> assertThat(it).asString().doesNotContain(password)));
            assertThat(output).contains("org.tbk.nostr.store.username").doesNotContain(password);
        }
    }

    @Test
    void itShouldStartIfTheDatabaseIsDown() {
        new ApplicationContextRunner().withConfiguration(AutoConfigurations.of(NostrStoreAutoConfiguration.class))
                .withPropertyValues("org.tbk.nostr.store.url=jdbc:postgresql://localhost:1/nostr")
                .run(context -> assertThat(context).hasNotFailed().getBean(EventStore.class).isInstanceOf(DeferredEventStore.class));
    }
}
