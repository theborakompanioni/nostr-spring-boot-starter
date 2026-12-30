package org.tbk.nostr.relay.plugin.pubkeyaccess.jdbc;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.tbk.nostr.identity.SimpleSigner;
import org.tbk.nostr.relay.plugin.jdbc.PluginSchema;
import org.tbk.nostr.relay.plugin.pubkeyaccess.PubkeyAccessEntry;
import org.tbk.nostr.relay.plugin.pubkeyaccess.PubkeyAccessEntry.Status;

import javax.sql.DataSource;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;

/**
 * What the table must do on every engine.
 */
public abstract class AbstractJdbcPubkeyAccessTest {
    private static final String HISTORY_TABLE = "nostr_relay_plugin_pubkey_access_schema_history";
    private static final Instant NOW = Instant.ofEpochSecond(1_700_000_000);

    private final AtomicReference<Instant> now = new AtomicReference<>(NOW);
    private final AtomicInteger connections = new AtomicInteger();

    private DataSource dataSource;

    /**
     * A new, empty database.
     */
    protected abstract DataSource newDatabase();

    private final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    };

    @BeforeEach
    void setUp() {
        DataSource database = newDatabase();
        this.dataSource = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{DataSource.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("getConnection")) {
                        connections.incrementAndGet();
                    }
                    return method.invoke(database, args);
                });
        PluginSchema.migrate(dataSource, "pubkey_access", JdbcPubkeyAccess.class);
    }

    private JdbcPubkeyAccess access() {
        return new JdbcPubkeyAccess(dataSource, clock);
    }

    private static XonlyPublicKey key() {
        return SimpleSigner.random().getPublicKey();
    }

    private void execute(String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
            statement.execute(sql);
        }
    }

    private long count(String sql) throws SQLException {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(sql)) {
            return result.next() ? result.getLong(1) : 0;
        }
    }

    @Test
    void itShouldCreateTableAndHistory() throws SQLException {
        assertThat(count("SELECT count(*) FROM nostr_relay_plugin_pubkey_access"), is(0L));
        assertThat(count("SELECT count(*) FROM " + HISTORY_TABLE + " WHERE version = '1'"), is(1L));
    }

    @Test
    void itShouldKeepTheEntriesOfAnExistingDatabase() throws SQLException {
        XonlyPublicKey pubkey = key();
        access().allow(pubkey, "friend");

        PluginSchema.migrate(dataSource, "pubkey_access", JdbcPubkeyAccess.class);

        assertThat(access().list(), contains(new PubkeyAccessEntry(pubkey, Status.ALLOWED, "friend", NOW)));
        assertThat(count("SELECT count(*) FROM " + HISTORY_TABLE + " WHERE version = '1'"), is(1L));
    }

    @Test
    void itShouldCreateTheTableBesideOtherTables() throws SQLException {
        execute("DROP TABLE nostr_relay_plugin_pubkey_access");
        execute("DROP TABLE " + HISTORY_TABLE);
        execute("CREATE TABLE other_table (id bigint)");

        PluginSchema.migrate(dataSource, "pubkey_access", JdbcPubkeyAccess.class);

        assertThat(count("SELECT count(*) FROM nostr_relay_plugin_pubkey_access"), is(0L));
    }

    @Test
    void itShouldAllowNobodyIfEmpty() {
        assertThat(access().isAllowed(key()), is(false));
    }

    @Test
    void itShouldAllowAndUnallow() {
        JdbcPubkeyAccess access = access();
        XonlyPublicKey pubkey = key();

        assertThat(access.allow(pubkey, "friend"), is(true));
        for (JdbcPubkeyAccess it : List.of(access, access())) {
            assertThat(it.isAllowed(pubkey), is(true));
            assertThat(it.isBanned(pubkey), is(false));
            assertThat(it.allowed(), contains(pubkey));
        }

        access.unallow(pubkey);
        assertNeither(access, pubkey);
    }

    @Test
    void itShouldBanAndUnban() {
        JdbcPubkeyAccess access = access();
        XonlyPublicKey pubkey = key();

        access.ban(pubkey, "spam");
        assertBanned(access, pubkey);

        access.unban(pubkey);
        assertNeither(access, pubkey);
    }

    @Test
    void itShouldBanAnAllowedKey() {
        JdbcPubkeyAccess access = access();
        XonlyPublicKey pubkey = key();
        access.allow(pubkey, "friend");

        now.set(NOW.plusSeconds(1));
        access.ban(pubkey, "spam");

        assertBanned(access, pubkey);
        assertThat(access.list(), contains(new PubkeyAccessEntry(pubkey, Status.BANNED, "spam", NOW.plusSeconds(1))));
    }

    @Test
    void itShouldNotAllowABannedKey() {
        JdbcPubkeyAccess access = access();
        XonlyPublicKey pubkey = key();
        access.ban(pubkey, "spam");

        now.set(NOW.plusSeconds(1));
        assertThat(access.allow(pubkey, "invited"), is(false));

        assertBanned(access, pubkey);
        assertThat(access.list(), contains(new PubkeyAccessEntry(pubkey, Status.BANNED, "spam", NOW)));
    }

    @Test
    void itShouldNotUnbanWithUnallow() {
        JdbcPubkeyAccess access = access();
        XonlyPublicKey pubkey = key();
        access.ban(pubkey, null);

        access.unallow(pubkey);

        assertBanned(access, pubkey);
    }

    @Test
    void itShouldNotUnallowWithUnban() {
        JdbcPubkeyAccess access = access();
        XonlyPublicKey pubkey = key();
        access.allow(pubkey, null);

        access.unban(pubkey);

        assertThat(access.isAllowed(pubkey), is(true));
        assertThat(access().isAllowed(pubkey), is(true));
    }

    @Test
    void itShouldHonourABanOfAnotherProcess() {
        JdbcPubkeyAccess access = access();
        XonlyPublicKey pubkey = key();
        access().ban(pubkey, "spam");
        assertThat(access.isBanned(pubkey), is(false));

        assertThat(access.allow(pubkey, "invited"), is(false));

        assertBanned(access, pubkey);
    }

    @Test
    void itShouldKeepWhatIsIteratedDuringChanges() {
        JdbcPubkeyAccess access = access();
        XonlyPublicKey first = key();
        XonlyPublicKey second = key();
        access.allow(first, null);
        access.ban(key(), null);

        Iterable<XonlyPublicKey> before = access.allowed();
        access.allow(second, null);
        access.unallow(first);

        assertThat(before, contains(first));
        assertThat("can be iterated again", before, contains(first));
        assertThat(access.allowed(), contains(second));
    }

    private void assertBanned(JdbcPubkeyAccess access, XonlyPublicKey pubkey) {
        for (JdbcPubkeyAccess it : List.of(access, access())) {
            assertThat(it.isBanned(pubkey), is(true));
            assertThat(it.isAllowed(pubkey), is(false));
            assertThat(it.allowed(), is(emptyIterable()));
        }
    }

    private void assertNeither(JdbcPubkeyAccess access, XonlyPublicKey pubkey) {
        for (JdbcPubkeyAccess it : List.of(access, access())) {
            assertThat(it.isAllowed(pubkey), is(false));
            assertThat(it.isBanned(pubkey), is(false));
            assertThat(it.allowed(), is(emptyIterable()));
        }
    }

    @Test
    void itShouldReplaceTheReason() {
        JdbcPubkeyAccess access = access();
        XonlyPublicKey pubkey = key();
        access.allow(pubkey, "first");

        now.set(NOW.plusSeconds(1));
        assertThat(access.allow(pubkey, null), is(true));

        assertThat(access.list(), contains(new PubkeyAccessEntry(pubkey, Status.ALLOWED, null, NOW.plusSeconds(1))));
    }

    @Test
    void itShouldListOldestFirst() {
        JdbcPubkeyAccess access = access();
        XonlyPublicKey first = key();
        XonlyPublicKey second = key();
        access.allow(first, "a");
        now.set(NOW.plusSeconds(1));
        access.ban(second, null);

        assertThat(access.list(), contains(
                new PubkeyAccessEntry(first, Status.ALLOWED, "a", NOW),
                new PubkeyAccessEntry(second, Status.BANNED, null, NOW.plusSeconds(1))));
    }

    @Test
    void itShouldNotQueryOnLookup() {
        JdbcPubkeyAccess access = access();
        XonlyPublicKey pubkey = key();
        access.allow(pubkey, null);

        connections.set(0);
        for (int i = 0; i < 100; i++) {
            access.isAllowed(pubkey);
            access.isAllowed(key());
        }
        assertThat(connections.get(), is(0));
    }

    @Test
    void itShouldPickUpRowsAfterReload() throws SQLException {
        JdbcPubkeyAccess access = access();
        XonlyPublicKey pubkey = key();
        execute("INSERT INTO nostr_relay_plugin_pubkey_access (pubkey, status, updated_at) VALUES ('%s', 'allowed', %d)"
                .formatted(pubkey.value.toHex(), NOW.getEpochSecond()));

        assertThat(access.isAllowed(pubkey), is(false));
        access.reload();
        assertThat(access.isAllowed(pubkey), is(true));
    }

    @Test
    void itShouldKeepTheListIfReloadFails() throws SQLException {
        JdbcPubkeyAccess access = access();
        XonlyPublicKey pubkey = key();
        access.allow(pubkey, null);

        execute("DROP TABLE nostr_relay_plugin_pubkey_access");
        access.reload();

        assertThat(access.isAllowed(pubkey), is(true));
    }

    @Test
    void itShouldSkipUnreadableRows() throws SQLException {
        JdbcPubkeyAccess access = access();
        XonlyPublicKey pubkey = key();
        XonlyPublicKey uppercase = key();
        execute("INSERT INTO nostr_relay_plugin_pubkey_access (pubkey, status, updated_at) VALUES ('npub1notahexkey', 'allowed', %d)"
                .formatted(NOW.getEpochSecond()));
        // not the form the list writes: it could not be removed
        execute("INSERT INTO nostr_relay_plugin_pubkey_access (pubkey, status, updated_at) VALUES ('%s', 'allowed', %d)"
                .formatted(uppercase.value.toHex().toUpperCase(), NOW.getEpochSecond()));
        execute("INSERT INTO nostr_relay_plugin_pubkey_access (pubkey, status, updated_at) VALUES ('%s', 'allowed', %d)"
                .formatted(key().value.toHex(), Long.MAX_VALUE));
        execute("INSERT INTO nostr_relay_plugin_pubkey_access (pubkey, status, updated_at) VALUES ('%s', 'allowed', %d)"
                .formatted(pubkey.value.toHex(), NOW.getEpochSecond()));

        access.reload();

        assertThat(access.isAllowed(pubkey), is(true));
        assertThat(access.isAllowed(uppercase), is(false));
        assertThat(access.list(), contains(new PubkeyAccessEntry(pubkey, Status.ALLOWED, null, NOW)));
        assertThat(access().isAllowed(pubkey), is(true));
    }

    // tables that were not created by the plugin have no constraint
    @Test
    void itShouldSkipRowsOfUnknownStatus() throws SQLException {
        execute("DROP TABLE nostr_relay_plugin_pubkey_access");
        execute("CREATE TABLE nostr_relay_plugin_pubkey_access (pubkey TEXT PRIMARY KEY, status TEXT, reason TEXT, updated_at BIGINT)");
        XonlyPublicKey pubkey = key();
        execute("INSERT INTO nostr_relay_plugin_pubkey_access VALUES ('%s', 'BANNED', NULL, 1)".formatted(pubkey.value.toHex()));
        execute("INSERT INTO nostr_relay_plugin_pubkey_access VALUES ('%s', NULL, NULL, 1)".formatted(key().value.toHex()));

        JdbcPubkeyAccess access = access();

        assertNeither(access, pubkey);
        assertThat(access.list(), is(empty()));
    }

    @Test
    void itShouldKeepWritesOnConnectionsThatDoNotCommitByThemselves() {
        JdbcPubkeyAccess access = new JdbcPubkeyAccess(noAutoCommit(dataSource), clock);
        XonlyPublicKey kept = key();
        XonlyPublicKey removed = key();

        access.allow(kept, null);
        access.allow(removed, null);
        access.unallow(removed);

        assertThat(access().isAllowed(kept), is(true));
        assertThat(access().isAllowed(removed), is(false));
    }

    // nobody commits a connection of this datasource when the other transaction ends
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void itShouldKeepWritesInATransactionOfAnotherDatasource(boolean rollback) {
        JdbcPubkeyAccess access = new JdbcPubkeyAccess(noAutoCommit(dataSource), clock);
        DataSource other = mock(DataSource.class, RETURNS_DEEP_STUBS);
        XonlyPublicKey pubkey = key();

        new TransactionTemplate(new DataSourceTransactionManager(other)).executeWithoutResult(status -> {
            assertThat(access.list(), is(empty()));
            access.ban(pubkey, null);
            assertThat(access.isBanned(pubkey), is(true));
            if (rollback) {
                status.setRollbackOnly();
            }
        });

        assertBanned(access, pubkey);
    }

    // e.g. a method that supports transactions, called without one: there is no commit either
    @Test
    void itShouldKeepWritesOnABoundConnectionWithoutATransaction() {
        DataSource pool = noAutoCommit(dataSource);
        JdbcPubkeyAccess access = new JdbcPubkeyAccess(pool, clock);
        TransactionTemplate supports = new TransactionTemplate(new DataSourceTransactionManager(pool));
        supports.setPropagationBehavior(TransactionDefinition.PROPAGATION_SUPPORTS);
        XonlyPublicKey pubkey = key();

        // the pool may have a single connection: not using the bound one would wait for it
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> supports.executeWithoutResult(status -> {
            new JdbcTemplate(pool).queryForList("SELECT pubkey FROM nostr_relay_plugin_pubkey_access");
            access.ban(pubkey, null);
        }));

        assertBanned(access, pubkey);
    }

    @Test
    void itShouldJoinTheCallersTransaction() {
        JdbcPubkeyAccess access = access();
        XonlyPublicKey committed = key();
        XonlyPublicKey rolledBack = key();

        // the pool may have a single connection: not joining would wait for it
        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> {
            transaction().executeWithoutResult(status -> {
                access.allow(committed, null);
                assertThat("not before commit", access.isAllowed(committed), is(false));
            });
            transaction().executeWithoutResult(status -> {
                access.allow(rolledBack, null);
                status.setRollbackOnly();
            });
        });

        for (JdbcPubkeyAccess it : List.of(access, access())) {
            assertThat(it.allowed(), contains(committed));
        }
    }

    // the connection is still bound, but nobody commits it anymore
    @Test
    void itShouldKeepWritesAfterTheTransactionEnded() {
        DataSource pool = noAutoCommit(dataSource);
        JdbcPubkeyAccess access = new JdbcPubkeyAccess(pool, clock);
        XonlyPublicKey pubkey = key();

        new TransactionTemplate(new DataSourceTransactionManager(pool)).executeWithoutResult(status ->
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        access.ban(pubkey, null);
                    }
                }));

        assertBanned(access, pubkey);
    }

    // as DataSourceTransactionManager does, which binds connections to the target
    @Test
    void itShouldJoinTheCallersTransactionBehindATransactionAwareProxy() throws SQLException {
        execute("CREATE TABLE other (id INTEGER)");
        JdbcPubkeyAccess access = new JdbcPubkeyAccess(new TransactionAwareDataSourceProxy(dataSource), clock);
        XonlyPublicKey pubkey = key();

        transaction().executeWithoutResult(status -> {
            new JdbcTemplate(dataSource).update("INSERT INTO other (id) VALUES (1)");
            access.allow(pubkey, null);
            status.setRollbackOnly();
        });

        assertThat(count("SELECT count(*) FROM other"), is(0L));
        assertNeither(access, pubkey);
        assertThat(access.list(), is(empty()));
    }

    @Test
    void itShouldReloadOnceWhenTheTransactionEnds() {
        AtomicInteger reloads = new AtomicInteger();
        JdbcPubkeyAccess access = new JdbcPubkeyAccess(dataSource, clock) {
            @Override
            public void reload() {
                reloads.incrementAndGet();
                super.reload();
            }
        };
        XonlyPublicKey first = key();
        XonlyPublicKey second = key();

        assertTimeoutPreemptively(Duration.ofSeconds(5), () -> transaction().executeWithoutResult(status -> {
            access.allow(first, null);
            access.allow(second, null);
            access.unallow(first);
        }));

        assertThat(reloads.get(), is(1));
        assertThat(access.allowed(), contains(second));
    }

    private TransactionTemplate transaction() {
        return new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    }

    private static DataSource noAutoCommit(DataSource dataSource) {
        return (DataSource) Proxy.newProxyInstance(AbstractJdbcPubkeyAccessTest.class.getClassLoader(), new Class<?>[]{DataSource.class},
                (proxy, method, args) -> {
                    Object result = method.invoke(dataSource, args);
                    if (result instanceof Connection connection) {
                        connection.setAutoCommit(false);
                    }
                    return result;
                });
    }

    @Test
    void itShouldNotLoseAWriteDuringAReload() throws Exception {
        Pause pause = new Pause();
        // held after the read, before the change in memory
        JdbcPubkeyAccess access = new JdbcPubkeyAccess(afterClose(dataSource, pause::here), clock);
        XonlyPublicKey pubkey = key();

        CompletableFuture<Void> reload = pause.runUntilPaused(access::reload);
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> access.allow(pubkey, null));
        } finally {
            pause.end();
        }
        reload.get(5, TimeUnit.SECONDS);

        assertThat(access.isAllowed(pubkey), is(true));
    }

    @Test
    void itShouldMatchTheTableAfterOverlappingWrites() throws Exception {
        Pause pause = new Pause();
        // held after the write, before the change in memory
        JdbcPubkeyAccess access = new JdbcPubkeyAccess(afterClose(dataSource, pause::here), clock);
        XonlyPublicKey pubkey = key();

        // in the table: allowed, then removed; in memory the other way round
        CompletableFuture<Void> allow = pause.runUntilPaused(() -> access.allow(pubkey, null));
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> access.unallow(pubkey));
        } finally {
            pause.end();
        }
        allow.get(5, TimeUnit.SECONDS);

        assertThat(access.list(), is(empty()));
        assertThat(access.isAllowed(pubkey), is(false));
    }

    @Test
    void itShouldKeepABanDuringAnAllowIfTheTableCannotBeReadAfterwards() throws Exception {
        assertBanWinsDuring((access, pubkey) -> access.allow(pubkey, null));
    }

    @Test
    void itShouldKeepABanDuringAnUnbanIfTheTableCannotBeReadAfterwards() throws Exception {
        assertBanWinsDuring(JdbcPubkeyAccess::unban);
    }

    private void assertBanWinsDuring(BiConsumer<JdbcPubkeyAccess, XonlyPublicKey> write) throws Exception {
        Pause pause = new Pause();
        AtomicBoolean unreadable = new AtomicBoolean();
        // held after the write, before the change in memory
        JdbcPubkeyAccess access = new JdbcPubkeyAccess(afterClose(unreadableIf(unreadable), pause::here), clock);
        XonlyPublicKey pubkey = key();

        CompletableFuture<Void> overlapping = pause.runUntilPaused(() -> write.accept(access, pubkey));
        try {
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> access.ban(pubkey, null));
            unreadable.set(true);
        } finally {
            pause.end();
        }
        overlapping.get(5, TimeUnit.SECONDS);

        assertThrows(DataAccessException.class, access::list);
        assertBanned(access, pubkey);
    }

    @Test
    void itShouldKeepAWriteIfTheTableCannotBeReadAfterwards() {
        AtomicBoolean unreadable = new AtomicBoolean();
        JdbcPubkeyAccess access = new JdbcPubkeyAccess(unreadableIf(unreadable), clock);
        XonlyPublicKey allowed = key();
        XonlyPublicKey banned = key();
        access.allow(allowed, null);
        access.ban(banned, null);

        unreadable.set(true);
        access.unallow(allowed);
        access.unban(banned);

        assertThrows(DataAccessException.class, access::list);
        assertNeither(access, allowed);
        assertNeither(access, banned);
    }

    private DataSource unreadableIf(AtomicBoolean unreadable) {
        return connections(dataSource, (connection, method, args) -> {
            if (unreadable.get() && method.getName().equals("prepareStatement") && ((String) args[0]).startsWith("SELECT")) {
                throw new SQLException("unreadable");
            }
            return method.invoke(connection, args);
        });
    }

    private static DataSource afterClose(DataSource dataSource, Runnable action) {
        return connections(dataSource, (connection, method, args) -> {
            Object result = method.invoke(connection, args);
            if (method.getName().equals("close")) {
                action.run();
            }
            return result;
        });
    }

    /**
     * A datasource whose connections pass all calls to the handler.
     */
    private static DataSource connections(DataSource dataSource, InvocationHandler handler) {
        ClassLoader classLoader = AbstractJdbcPubkeyAccessTest.class.getClassLoader();
        return (DataSource) Proxy.newProxyInstance(classLoader, new Class<?>[]{DataSource.class}, (proxy, method, args) -> {
            Object result = method.invoke(dataSource, args);
            if (!(result instanceof Connection connection)) {
                return result;
            }
            return Proxy.newProxyInstance(classLoader, new Class<?>[]{Connection.class},
                    (connectionProxy, connectionMethod, connectionArgs) -> {
                        try {
                            return handler.invoke(connection, connectionMethod, connectionArgs);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
        });
    }

    /**
     * Holds one thread at {@link #here()}; all others pass.
     */
    private static final class Pause {
        private final CountDownLatch reached = new CountDownLatch(1);
        private final CountDownLatch ended = new CountDownLatch(1);
        private volatile Thread paused;

        CompletableFuture<Void> runUntilPaused(Runnable action) throws InterruptedException {
            CompletableFuture<Void> result = CompletableFuture.runAsync(() -> {
                paused = Thread.currentThread();
                action.run();
            });
            assertThat(reached.await(5, TimeUnit.SECONDS), is(true));
            return result;
        }

        void here() {
            if (Thread.currentThread() == paused) {
                reached.countDown();
                try {
                    ended.await();
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }
        }

        void end() {
            // only the first pass of the thread is held
            paused = null;
            ended.countDown();
        }
    }
}
