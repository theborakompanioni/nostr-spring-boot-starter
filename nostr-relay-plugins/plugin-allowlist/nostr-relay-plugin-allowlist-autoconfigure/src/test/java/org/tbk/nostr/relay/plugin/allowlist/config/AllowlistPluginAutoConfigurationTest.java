package org.tbk.nostr.relay.plugin.allowlist.config;

import com.google.common.base.Throwables;
import com.google.protobuf.ByteString;
import com.zaxxer.hikari.HikariDataSource;
import fr.acinq.bitcoin.XonlyPublicKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.context.properties.bind.validation.BindValidationException;
import org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration;
import org.springframework.boot.jdbc.autoconfigure.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.validation.BindException;
import org.springframework.validation.ValidationUtils;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.nip11.RelayInfoDocument;
import org.tbk.nostr.proto.Event;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.relay.config.nip11.RelayInfoDocumentCustomizer;
import org.tbk.nostr.relay.plugin.allowlist.Allowlist;
import org.tbk.nostr.relay.plugin.allowlist.StaticAllowlist;
import org.tbk.nostr.relay.plugin.allowlist.jdbc.AllowlistEntry;
import org.tbk.nostr.relay.plugin.allowlist.jdbc.AllowlistSchema;
import org.tbk.nostr.relay.plugin.allowlist.jdbc.JdbcAllowlist;
import org.tbk.nostr.relay.plugin.allowlist.validation.AllowlistValidator;
import org.tbk.nostr.store.EventStore;
import org.tbk.nostr.store.StoredEvent;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class AllowlistPluginAutoConfigurationTest {
    private static final String PREFIX = "org.tbk.nostr.relay.plugin.allowlist.";

    @TempDir
    Path directory;

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(AllowlistPluginAutoConfiguration.class));

    private ApplicationContextRunner database(String file) {
        return runner.withConfiguration(AutoConfigurations.of(DataSourceAutoConfiguration.class))
                .withPropertyValues(
                        "spring.datasource.url=jdbc:sqlite:" + directory.resolve(file),
                        "spring.datasource.hikari.maximum-pool-size=1",
                        PREFIX + "enabled=true",
                        PREFIX + "source=database");
    }

    private static String error(AllowlistValidator validator, XonlyPublicKey author, int kind) {
        Event event = Event.newBuilder().setPubkey(ByteString.copyFrom(author.value.toByteArray())).setKind(kind).build();
        BindException errors = new BindException(event, "event");
        ValidationUtils.invokeValidator(validator, event, errors);
        return errors.hasErrors() ? errors.getAllErrors().getFirst().getDefaultMessage() : null;
    }

    private static String rootCauseMessage(Throwable failure) {
        Throwable rootCause = Throwables.getRootCause(failure);
        if (rootCause instanceof BindValidationException e) {
            return e.getValidationErrors().getAllErrors().getFirst().getDefaultMessage();
        }
        return rootCause.getMessage();
    }

    @Test
    void itShouldBeOffByDefault() {
        runner.withPropertyValues(PREFIX + "allowed=66b981cf8a15c68671d195dfabcd259b20dddc79f62f06fe578fe08258e7e0f8")
                .run(context -> {
                    assertThat(context.getStartupFailure(), is(nullValue()));
                    assertThat(context.getBeansOfType(Allowlist.class).values(), is(empty()));
                    assertThat(context.getBeansOfType(AllowlistValidator.class).values(), is(empty()));
                });
    }

    @Test
    void itShouldUseProperties() {
        runner.withPropertyValues(PREFIX + "enabled=true", PREFIX + "allowed="
                                  + "npub17vvjdx582l5yaxmd4kfjtjm5jvlkf62f03xr4rmh2umpu78d74jqxhkuj6,"
                                  + "66b981cf8a15c68671d195dfabcd259b20dddc79f62f06fe578fe08258e7e0f8")
                .run(context -> {
                    assertThat(context.getStartupFailure(), is(nullValue()));
                    assertThat(context.getBean(Allowlist.class), is(instanceOf(StaticAllowlist.class)));
                    assertThat(context.getBean(Allowlist.class).isAllowed(SimpleSigner.random().getPublicKey()), is(false));
                    assertThat(context.getBeansOfType(AllowlistValidator.class).values(), hasSize(1));
                });
    }

    @Test
    void itShouldAllowNobodyWithEmptyProperties(CapturedOutput output) {
        runner.withPropertyValues(PREFIX + "enabled=true").run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(context.getBean(Allowlist.class).isAllowed(SimpleSigner.random().getPublicKey()), is(false));
            assertThat(output.getOut(), containsString("WARN"));
            assertThat(output.getOut(), containsString("The allowlist is empty: nobody may publish events."));
        });
    }

    @Test
    void itShouldUseTheDatabase(CapturedOutput output) {
        database("database.db").run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(output.getOut(), containsString("The allowlist is empty: nobody may publish events."));
            JdbcAllowlist allowlist = context.getBean(JdbcAllowlist.class);
            XonlyPublicKey pubkey = SimpleSigner.random().getPublicKey();
            allowlist.allow(pubkey, null, null);
            assertThat(context.getBean(Allowlist.class).isAllowed(pubkey), is(true));

            JdbcTemplate jdbc = new JdbcTemplate(context.getBean(DataSource.class));
            assertThat(jdbc.queryForObject("SELECT count(*) FROM nostr_relay_plugin_allowlist_schema_history WHERE version = '1'", Integer.class), is(1));
        });
    }

    @Test
    void itShouldReloadTheDatabase() {
        database("reload.db").withPropertyValues(PREFIX + "database.refresh-interval=50ms").run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            XonlyPublicKey pubkey = SimpleSigner.random().getPublicKey();
            new JdbcTemplate(context.getBean(DataSource.class)).update(
                    "INSERT INTO nostr_relay_plugin_allowlist (pubkey, created_at) VALUES (?, 1)", pubkey.value.toHex());

            long deadline = System.currentTimeMillis() + 5_000;
            while (!context.getBean(Allowlist.class).isAllowed(pubkey) && System.currentTimeMillis() < deadline) {
                Thread.sleep(20);
            }
            assertThat(context.getBean(Allowlist.class).isAllowed(pubkey), is(true));
        });
    }

    @Test
    void itShouldRefuseAllowedWithDatabase() {
        database("both.db").withPropertyValues(PREFIX + "allowed=66b981cf8a15c68671d195dfabcd259b20dddc79f62f06fe578fe08258e7e0f8")
                .run(context -> assertThat(rootCauseMessage(context.getStartupFailure()),
                        is("allowed must be empty with source database")));
    }

    @Test
    void itShouldRequireADataSourceForTheDatabase() {
        runner.withPropertyValues(PREFIX + "enabled=true", PREFIX + "source=database")
                .run(context -> assertThat(context.getStartupFailure(), is(notNullValue())));
    }

    @Test
    void itShouldNotTouchTheSchemaIfToldSo() {
        database("untouched.db").withPropertyValues(PREFIX + "database.initialize-schema=false")
                .run(context -> {
                    // without migration the table is missing: the list cannot be read
                    assertThat(rootCauseMessage(context.getStartupFailure()), containsString("nostr_relay_plugin_allowlist"));
                    try (HikariDataSource dataSource = new HikariDataSource()) {
                        dataSource.setJdbcUrl("jdbc:sqlite:" + directory.resolve("untouched.db"));
                        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
                        assertThat(jdbc.queryForList("SELECT name FROM sqlite_master WHERE type = 'table'"), is(empty()));
                    }
                });
    }

    @Test
    void itShouldRefuseVanishWithoutEventStore() {
        runner.withPropertyValues(PREFIX + "enabled=true").run(context -> {
            AllowlistValidator validator = context.getBean(AllowlistValidator.class);
            assertThat(error(validator, SimpleSigner.random().getPublicKey(), 62), is("blocked: pubkey is not allowed."));
        });
    }

    @Test
    void itShouldAcceptVanishOfAuthorWithEventsInTheStore() {
        XonlyPublicKey withEvents = SimpleSigner.random().getPublicKey();
        EventStore store = mock(EventStore.class);
        when(store.appliesVanish()).thenReturn(true);
        when(store.query(any(Filter.class))).thenAnswer(invocation -> {
            Filter filter = invocation.getArgument(0);
            boolean match = filter.getLimit() == 1
                            && filter.getAuthors().getValuesList().equals(List.of(ByteString.copyFrom(withEvents.value.toByteArray())));
            return match ? List.of(mock(StoredEvent.class)) : List.of();
        });
        runner.withPropertyValues(PREFIX + "enabled=true").withBean(EventStore.class, () -> store).run(context -> {
            AllowlistValidator validator = context.getBean(AllowlistValidator.class);
            assertThat(error(validator, withEvents, 62), is(nullValue()));
            assertThat(error(validator, withEvents, 1), is("blocked: pubkey is not allowed."));
            assertThat(error(validator, SimpleSigner.random().getPublicKey(), 62), is("blocked: pubkey is not allowed."));
        });
    }

    @Test
    void itShouldRefuseVanishIfTheStoreDoesNotApplyIt() {
        EventStore store = mock(EventStore.class);
        when(store.appliesVanish()).thenReturn(false);
        when(store.query(any(Filter.class))).thenReturn(List.of(mock(StoredEvent.class)));
        runner.withPropertyValues(PREFIX + "enabled=true")
                .withBean(EventStore.class, () -> store)
                .run(context -> {
                    AllowlistValidator validator = context.getBean(AllowlistValidator.class);
                    assertThat(error(validator, SimpleSigner.random().getPublicKey(), 62), is("blocked: pubkey is not allowed."));
                });
    }

    @Test
    void itShouldFailOnTheOldPrefix() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AllowlistPluginAutoConfiguration.class, AllowlistLegacyPropertiesAutoConfiguration.class))
                .withPropertyValues("org.tbk.nostr.plugin.allowlist.allowed[0]=66b981cf8a15c68671d195dfabcd259b20dddc79f62f06fe578fe08258e7e0f8")
                .run(context -> assertThat(rootCauseMessage(context.getStartupFailure()),
                        is("org.tbk.nostr.plugin.allowlist is no longer read: use org.tbk.nostr.relay.plugin.allowlist (with enabled: true)")));
    }

    @Test
    void itShouldStartWithoutTheOldPrefix() {
        new ApplicationContextRunner()
                .withConfiguration(AutoConfigurations.of(AllowlistLegacyPropertiesAutoConfiguration.class))
                .run(context -> assertThat(context.getStartupFailure(), is(nullValue())));
    }

    @Test
    void itShouldAdvertiseRestrictedWrites() {
        runner.withPropertyValues(PREFIX + "enabled=true").run(context -> {
            RelayInfoDocument.Limitation.Builder limitation = RelayInfoDocument.Limitation.newBuilder();
            context.getBean(RelayInfoDocumentCustomizer.class).customize(RelayInfoDocument.newBuilder(), limitation);
            assertThat(limitation.build().getRestrictedWrites(), is(true));
        });
    }

    @Test
    void throwOnInvalidPropertiesValues0() {
        runner.withPropertyValues(PREFIX + "enabled=true", PREFIX + "allowed=npub1_invalidnpub")
                .run(context -> assertThat(rootCauseMessage(context.getStartupFailure()), is("Error while parsing pubkey")));
    }

    @Test
    void throwOnInvalidPropertiesValues1() {
        runner.withPropertyValues(PREFIX + "enabled=true", PREFIX + "allowed=0000000000000000000005dfabcd259b20dddc79f62f06fe578fe08258e7e0f8")
                .run(context -> assertThat(rootCauseMessage(context.getStartupFailure()), is("Value must be a valid public key")));
    }

    @Test
    void itShouldRefuseANonPositiveRefreshInterval() {
        database("interval.db").withPropertyValues(PREFIX + "database.refresh-interval=0s")
                .run(context -> assertThat(rootCauseMessage(context.getStartupFailure()),
                        is("refresh-interval must be positive")));
    }

    @Test
    void itShouldUseACustomAllowlistWithTheDatabaseSource() {
        Allowlist custom = pubkey -> true;
        database("custom.db").withBean("myAllowlist", Allowlist.class, () -> custom).run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(context.getBean(Allowlist.class), is(sameInstance(custom)));
            assertThat(context.getBeansOfType(JdbcAllowlist.class).values(), is(empty()));
        });
    }

    @Test
    void itShouldExplainAMissingJdbcModule() {
        runner.withClassLoader(new FilteredClassLoader(JdbcAllowlist.class))
                .withPropertyValues(PREFIX + "enabled=true", PREFIX + "source=database")
                .run(context -> assertThat(rootCauseMessage(context.getStartupFailure()),
                        is("source database needs the module nostr-relay-plugin-allowlist-jdbc")));
    }

    @Test
    void itShouldRefuseAnUnsupportedDatabase() throws Exception {
        DataSource dataSource = mock(DataSource.class, RETURNS_DEEP_STUBS);
        when(dataSource.getConnection().getMetaData().getDatabaseProductName()).thenReturn("H2");
        runner.withBean(DataSource.class, () -> dataSource)
                .withPropertyValues(PREFIX + "enabled=true", PREFIX + "source=database")
                .run(context -> assertThat(rootCauseMessage(context.getStartupFailure()),
                        is("The allowlist supports postgres and sqlite, not: H2")));
    }

    @Test
    void itShouldWarnIfAllEntriesExpired(CapturedOutput output) {
        try (HikariDataSource dataSource = new HikariDataSource()) {
            dataSource.setJdbcUrl("jdbc:sqlite:" + directory.resolve("expired.db"));
            AllowlistSchema.migrate(dataSource, AllowlistSchema.SQLITE);
            new JdbcAllowlist(dataSource, Clock.systemUTC()).allow(SimpleSigner.random().getPublicKey(), null, Instant.now().minusSeconds(1));
        }
        database("expired.db").run(context -> {
            assertThat(context.getStartupFailure(), is(nullValue()));
            assertThat(output.getOut(), containsString("The allowlist is empty: nobody may publish events."));
        });
    }

    @Test
    void itShouldJoinTheCallersTransaction() {
        database("transaction.db")
                .withConfiguration(AutoConfigurations.of(DataSourceTransactionManagerAutoConfiguration.class))
                .run(context -> {
                    assertThat(context.getStartupFailure(), is(nullValue()));
                    JdbcAllowlist allowlist = context.getBean(JdbcAllowlist.class);
                    TransactionTemplate transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
                    XonlyPublicKey committed = SimpleSigner.random().getPublicKey();
                    XonlyPublicKey rolledBack = SimpleSigner.random().getPublicKey();

                    // the pool has a single connection: not joining would wait for it
                    assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
                        transaction.executeWithoutResult(status -> {
                            allowlist.allow(committed, null, null);
                            assertThat("not before commit", allowlist.isAllowed(committed), is(false));
                        });
                        transaction.executeWithoutResult(status -> {
                            allowlist.allow(rolledBack, null, null);
                            status.setRollbackOnly();
                        });
                    });

                    assertThat(allowlist.isAllowed(committed), is(true));
                    assertThat(allowlist.isAllowed(rolledBack), is(false));
                    assertThat(allowlist.list().stream().map(AllowlistEntry::pubkey).toList(), contains(committed));
                });
    }

    @Test
    void itShouldReloadOnceWhenTheTransactionEnds() {
        database("reload-once.db")
                .withConfiguration(AutoConfigurations.of(DataSourceTransactionManagerAutoConfiguration.class))
                .run(context -> {
                    assertThat(context.getStartupFailure(), is(nullValue()));
                    AtomicInteger reloads = new AtomicInteger();
                    JdbcAllowlist allowlist = new TransactionAwareJdbcAllowlist(context.getBean(DataSource.class), Clock.systemUTC()) {
                        @Override
                        public void reload() {
                            reloads.incrementAndGet();
                            super.reload();
                        }
                    };
                    TransactionTemplate transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
                    XonlyPublicKey first = SimpleSigner.random().getPublicKey();
                    XonlyPublicKey second = SimpleSigner.random().getPublicKey();

                    // the pool has a single connection: reading with another one would wait for it
                    assertTimeoutPreemptively(Duration.ofSeconds(5), () -> transaction.executeWithoutResult(status -> {
                        allowlist.allow(first, null, null);
                        allowlist.allow(second, null, null);
                        allowlist.remove(first);
                    }));

                    assertThat(reloads.get(), is(1));
                    assertThat(allowlist.isAllowed(first), is(false));
                    assertThat(allowlist.isAllowed(second), is(true));
                });
    }

    @Test
    void itShouldKeepAWriteOutsideTheTransactionOnRollback() {
        database("other-manager.db")
                .run(context -> {
                    assertThat(context.getStartupFailure(), is(nullValue()));
                    JdbcAllowlist allowlist = context.getBean(JdbcAllowlist.class);
                    DataSource other = new DriverManagerDataSource("jdbc:sqlite:" + directory.resolve("other.db"));
                    TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(other));
                    XonlyPublicKey pubkey = SimpleSigner.random().getPublicKey();

                    transaction.executeWithoutResult(status -> {
                        allowlist.allow(pubkey, null, null);
                        status.setRollbackOnly();
                    });

                    assertThat(allowlist.list().stream().map(AllowlistEntry::pubkey).toList(), contains(pubkey));
                    assertThat(allowlist.isAllowed(pubkey), is(true));
                });
    }

    // the transaction holds the only connection, which the reload waits for
    @Test
    void itShouldWriteInATransactionWhileAReloadWaitsForTheConnection() {
        database("reload-waits.db")
                .withConfiguration(AutoConfigurations.of(DataSourceTransactionManagerAutoConfiguration.class))
                .run(context -> {
                    assertThat(context.getStartupFailure(), is(nullValue()));
                    JdbcAllowlist allowlist = context.getBean(JdbcAllowlist.class);
                    HikariDataSource pool = context.getBean(HikariDataSource.class);
                    TransactionTemplate transaction = new TransactionTemplate(context.getBean(PlatformTransactionManager.class));
                    XonlyPublicKey pubkey = SimpleSigner.random().getPublicKey();

                    CompletableFuture<Void> reload = assertTimeoutPreemptively(Duration.ofSeconds(5), () -> transaction.execute(status -> {
                        CompletableFuture<Void> waiting = CompletableFuture.runAsync(allowlist::reload);
                        while (pool.getHikariPoolMXBean().getThreadsAwaitingConnection() == 0) {
                            Thread.onSpinWait();
                        }
                        allowlist.allow(pubkey, null, null);
                        return waiting;
                    }));
                    reload.get(5, TimeUnit.SECONDS);

                    assertThat(allowlist.isAllowed(pubkey), is(true));
                });
    }
}
