package org.tbk.nostr.relay.plugin.jdbc;

import com.google.common.base.Throwables;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Optional;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PluginJdbcAutoConfigurationTest {

    private static final String POOL_SIZE = "org.tbk.nostr.relay.plugin.jdbc.sqlite-reader-pool-size=";

    @TempDir
    Path directory;

    private final ApplicationContextRunner withoutDatabase = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(PluginJdbcAutoConfiguration.class));

    private ApplicationContextRunner sqlite(String database) {
        return withoutDatabase.withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class))
                .withPropertyValues("spring.datasource.url=jdbc:sqlite:" + database, "spring.datasource.hikari.maximum-pool-size=1");
    }

    private ApplicationContextRunner sqliteWal() {
        return sqlite(directory.resolve("wal.db") + "?journal_mode=WAL&temp_store=MEMORY");
    }

    private static PluginReads reads(ApplicationContext context) {
        return context.getBean(PluginReads.class);
    }

    private static JdbcTemplate application(ApplicationContext context) {
        return new JdbcTemplate(context.getBean(DataSource.class));
    }

    private static Long count(JdbcOperations jdbc) {
        return jdbc.queryForObject("SELECT count(*) FROM example", Long.class);
    }

    @Test
    void itShouldNotWaitForTheWriterOfSqlite() {
        sqliteWal().run(context -> {
            application(context).execute("CREATE TABLE example (id INTEGER)");
            application(context).execute("INSERT INTO example VALUES (1)");
            PluginReads reads = reads(context);

            try (Connection writer = context.getBean(DataSource.class).getConnection(); Statement statement = writer.createStatement()) {
                writer.setAutoCommit(false);
                statement.execute("INSERT INTO example VALUES (2)");

                Long count = assertTimeoutPreemptively(Duration.ofSeconds(5), () -> reads.read(PluginJdbcAutoConfigurationTest::count));
                assertThat("only what is committed", count, is(1L));

                writer.commit();
                assertThat(reads.read(PluginJdbcAutoConfigurationTest::count), is(2L));
            }
        });
    }

    // the only connection of the application is in use by the transaction
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void itShouldReadWithinTheTransaction(boolean proxy) {
        ApplicationContextRunner runner = proxy
                ? sqliteWal().withBean("proxyPostProcessor", TransactionAwareProxyPostProcessor.class)
                : sqliteWal();
        runner.run(context -> {
            application(context).execute("CREATE TABLE example (id INTEGER)");
            DataSource dataSource = context.getBean(DataSource.class);

            assertTimeoutPreemptively(Duration.ofSeconds(5), () ->
                    new TransactionTemplate(new DataSourceTransactionManager(dataSource)).executeWithoutResult(status -> {
                        application(context).execute("INSERT INTO example VALUES (1)");
                        assertThat(reads(context).read(PluginJdbcAutoConfigurationTest::count), is(1L));
                        status.setRollbackOnly();
                    }));

            assertThat(reads(context).read(PluginJdbcAutoConfigurationTest::count), is(0L));
        });
    }

    @Test
    void itShouldNotWriteToSqlite() {
        sqliteWal().run(context -> {
            application(context).execute("CREATE TABLE example (id INTEGER)");

            assertThrows(DataAccessException.class, () -> reads(context).read(jdbc -> jdbc.update("INSERT INTO example VALUES (1)")));

            assertThat(count(application(context)), is(0L));
        });
    }

    @Test
    void itShouldUseTheSettingsOfTheApplication() {
        sqliteWal().withPropertyValues(POOL_SIZE + 3).run(context -> {
            assertThat(reads(context).read(jdbc -> jdbc.queryForObject("PRAGMA temp_store", Integer.class)), is(2));
            assertThat(queryTimeout(reads(context)), is(5));

            HikariDataSource pool = ((JdbcPluginReads) reads(context)).reader();
            assertThat(pool.getMaximumPoolSize(), is(3));
            assertThat(pool.getConnectionTimeout(), is(5_000L));
        });
    }

    private static int queryTimeout(PluginReads reads) {
        return reads.read(jdbc -> jdbc.query("SELECT 1", row -> {
            row.next();
            return row.getStatement().getQueryTimeout();
        }));
    }

    @Test
    void itShouldCloseItsConnections() {
        HikariDataSource[] pool = new HikariDataSource[1];
        sqliteWal().run(context -> {
            pool[0] = ((JdbcPluginReads) reads(context)).reader();
            reads(context).read(jdbc -> jdbc.queryForObject("SELECT 1", Integer.class));
            assertThat(pool[0].isClosed(), is(false));
        });
        assertThat(pool[0].isClosed(), is(true));
    }

    // the connection would be held until the end of the other transaction
    @ParameterizedTest
    @ValueSource(ints = {TransactionDefinition.PROPAGATION_REQUIRED, TransactionDefinition.PROPAGATION_SUPPORTS})
    void itShouldNotHoldAConnectionInTransactionsOfOthers(int propagation) {
        TransactionTemplate other = new TransactionTemplate(new DataSourceTransactionManager(mock(DataSource.class, RETURNS_DEEP_STUBS)));
        other.setPropagationBehavior(propagation);
        for (ApplicationContextRunner runner : List.of(sqliteWal().withPropertyValues(POOL_SIZE + 1), sqlite(":memory:"))) {
            runner.run(context -> {
                PluginReads reads = reads(context);
                DataSource dataSource = context.getBean(DataSource.class);
                HikariDataSource pool = Optional.ofNullable(((JdbcPluginReads) reads).reader()).orElse((HikariDataSource) dataSource);

                other.executeWithoutResult(status -> {
                    assertThat(reads.read(jdbc -> jdbc.queryForObject("SELECT 1", Integer.class)), is(1));
                    assertThat(pool.getHikariPoolMXBean().getActiveConnections(), is(0));
                    assertThat(reads.read(jdbc -> jdbc.queryForObject("SELECT 2", Integer.class)), is(2));
                    assertThat(TransactionSynchronizationManager.hasResource(dataSource), is(false));
                });
            });
        }
    }

    @Test
    void itShouldTranslateAMissingConnection() {
        sqliteWal().run(context -> {
            PluginReads reads = reads(context);
            ((JdbcPluginReads) reads).close();
            assertThrows(DataAccessException.class, () -> reads.read(jdbc -> 1));
        });
    }

    // e.g. spring boot needs a single datasource for its JdbcTemplate
    @Test
    void itShouldNotAddADatasource() {
        sqliteWal().run(context -> {
            reads(context);
            assertThat(context.getBeansOfType(DataSource.class), is(aMapWithSize(1)));
        });
    }

    @Test
    void itShouldOpenNothingUnlessNeeded() {
        sqliteWal().run(context -> {
            assertThat(context.containsBean("pluginReads"), is(true));
            assertThat(context.getBeanFactory().containsSingleton("pluginReads"), is(false));
        });
    }

    // the connection of a database in memory is its only one; without WAL, reads and writes block each other
    @ParameterizedTest
    @ValueSource(strings = {":memory:", "file:example?mode=memory", "", "delete.db"})
    void itShouldUseTheApplicationsDatasourceWithoutWal(String database) {
        sqlite(database.endsWith(".db") ? directory.resolve(database).toString() : database).run(context -> {
            application(context).execute("CREATE TABLE example (id INTEGER)");

            assertThat(reads(context).read(PluginJdbcAutoConfigurationTest::count), is(0L));
            assertThat(((JdbcPluginReads) reads(context)).reader(), is(nullValue()));
            assertThat(queryTimeout(reads(context)), is(5));
        });
    }

    @Test
    void itShouldUseTheApplicationsDatasourceWithPostgres() throws Exception {
        DataSource postgres = mock(DataSource.class, RETURNS_DEEP_STUBS);
        when(postgres.getConnection().getMetaData().getDatabaseProductName()).thenReturn("PostgreSQL");

        withoutDatabase.withBean(DataSource.class, () -> postgres)
                .run(context -> assertThat(((JdbcPluginReads) reads(context)).reader(), is(nullValue())));
    }

    @Test
    void itShouldRefuseAnInvalidPoolSize() {
        sqliteWal().withPropertyValues(POOL_SIZE + 0).run(context ->
                assertThat(Throwables.getRootCause(context.getStartupFailure()).getMessage(), is("sqlite-reader-pool-size must be positive")));
    }

    @Test
    void itShouldPreferTheBeanOfTheApplication() {
        PluginReads own = PluginReads.of(mock(DataSource.class));
        sqliteWal().withBean("own", PluginReads.class, () -> own)
                .run(context -> assertThat(reads(context), is(sameInstance(own))));
    }

    @Test
    void itShouldDoNothingWithoutADatasource() {
        withoutDatabase.run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(context.getBeansOfType(PluginReads.class), is(anEmptyMap()));
        });
    }

    static class TransactionAwareProxyPostProcessor implements BeanPostProcessor {
        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) {
            return bean instanceof HikariDataSource dataSource ? new TransactionAwareDataSourceProxy(dataSource) : bean;
        }
    }
}
