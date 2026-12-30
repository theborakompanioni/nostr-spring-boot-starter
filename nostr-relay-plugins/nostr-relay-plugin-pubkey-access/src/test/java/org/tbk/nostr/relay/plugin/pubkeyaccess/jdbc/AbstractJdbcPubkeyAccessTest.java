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
import org.tbk.nostr.relay.plugin.jdbc.PluginReads;
import org.tbk.nostr.relay.plugin.jdbc.PluginSchema;
import org.tbk.nostr.relay.plugin.pubkeyaccess.PubkeyAccessEntry;
import org.tbk.nostr.relay.plugin.pubkeyaccess.PubkeyAccessEntry.Status;

import javax.sql.DataSource;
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
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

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
        this.dataSource = newDatabase();
        PluginSchema.migrate(dataSource, "pubkey_access", JdbcPubkeyAccess.class);
    }

    /**
     * How the table is read.
     */
    protected PluginReads reads(DataSource dataSource) {
        return PluginReads.of(dataSource);
    }

    private JdbcPubkeyAccess access(DataSource dataSource) {
        return new JdbcPubkeyAccess(dataSource, reads(dataSource), clock);
    }

    private JdbcPubkeyAccess access() {
        return access(dataSource);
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

        assertThat(access.allow(pubkey, "invited"), is(false));

        assertBanned(access, pubkey);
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
    void itShouldSeeChangesOfOthersAtOnce() throws SQLException {
        JdbcPubkeyAccess access = access();
        XonlyPublicKey pubkey = key();
        assertNeither(access, pubkey);

        execute("INSERT INTO nostr_relay_plugin_pubkey_access (pubkey, status, updated_at) VALUES ('%s', 'allowed', %d)"
                .formatted(pubkey.value.toHex(), NOW.getEpochSecond()));
        assertThat(access.isAllowed(pubkey), is(true));

        execute("UPDATE nostr_relay_plugin_pubkey_access SET status = 'banned'");
        assertBanned(access, pubkey);
    }

    // neither allowed nor banned would let banned keys publish in open mode
    @Test
    void itShouldFailIfTheTableCannotBeRead() throws SQLException {
        JdbcPubkeyAccess access = access();
        execute("DROP TABLE nostr_relay_plugin_pubkey_access");

        assertThrows(DataAccessException.class, () -> access.isAllowed(key()));
        assertThrows(DataAccessException.class, () -> access.isBanned(key()));
        assertThrows(DataAccessException.class, () -> access.allowed().iterator().hasNext());
        IllegalStateException e = assertThrows(IllegalStateException.class, this::access);
        assertThat(e.getMessage(), containsString("nostr_relay_plugin_pubkey_access"));
    }

    @ParameterizedTest
    @ValueSource(ints = {PubkeyAccessTable.BATCH_SIZE, 2 * PubkeyAccessTable.BATCH_SIZE + 1})
    void itShouldIterateAllAllowedKeys(int size) {
        JdbcPubkeyAccess access = access();
        Set<XonlyPublicKey> expected = new HashSet<>();
        transaction().executeWithoutResult(status -> {
            while (expected.size() < size) {
                XonlyPublicKey pubkey = key();
                access.allow(pubkey, null);
                expected.add(pubkey);
                access.ban(key(), null);
            }
        });

        List<XonlyPublicKey> actual = new ArrayList<>();
        // the pool may have a single connection: none may be held in between
        assertTimeoutPreemptively(Duration.ofSeconds(30), () -> {
            for (XonlyPublicKey pubkey : access.allowed()) {
                actual.add(pubkey);
                if (actual.size() % 500 == 1) {
                    assertThat(access.isAllowed(pubkey), is(true));
                }
            }
        });

        assertThat(actual, hasSize(size));
        assertThat(new HashSet<>(actual), is(expected));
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

        assertThat(access.isAllowed(pubkey), is(true));
        assertThat(access.allowed(), hasItem(pubkey));
        assertThat(access.allowed(), not(hasItem(uppercase)));
        assertThat(access.isAllowed(uppercase), is(false));
        assertThat(access.list(), contains(new PubkeyAccessEntry(pubkey, Status.ALLOWED, null, NOW)));
        assertThat(access().isAllowed(pubkey), is(true));
    }

    // tables that were not created by the plugin have no constraint
    @Test
    void itShouldRefuseRowsOfUnknownStatus() throws SQLException {
        execute("DROP TABLE nostr_relay_plugin_pubkey_access");
        execute("CREATE TABLE nostr_relay_plugin_pubkey_access (pubkey TEXT PRIMARY KEY, status TEXT, reason TEXT, updated_at BIGINT)");
        XonlyPublicKey pubkey = key();
        execute("INSERT INTO nostr_relay_plugin_pubkey_access VALUES ('%s', 'BANNED', NULL, 1)".formatted(pubkey.value.toHex()));
        XonlyPublicKey none = key();
        execute("INSERT INTO nostr_relay_plugin_pubkey_access VALUES ('%s', NULL, NULL, 1)".formatted(none.value.toHex()));

        JdbcPubkeyAccess access = access();

        // it could be a ban
        for (XonlyPublicKey it : List.of(pubkey, none)) {
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> access.isBanned(it));
            assertThat(e.getMessage(), containsString(it.value.toHex()));
            assertThrows(IllegalStateException.class, () -> access.isAllowed(it));
        }
        assertThat(access.allowed(), is(emptyIterable()));
        assertThat(access.list(), is(empty()));
    }

    @Test
    void itShouldKeepWritesOnConnectionsThatDoNotCommitByThemselves() {
        JdbcPubkeyAccess access = access(noAutoCommit(dataSource));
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
        JdbcPubkeyAccess access = access(noAutoCommit(dataSource));
        DataSource other = mock(DataSource.class, RETURNS_DEEP_STUBS);
        XonlyPublicKey pubkey = key();

        new TransactionTemplate(new DataSourceTransactionManager(other)).executeWithoutResult(status -> {
            assertThat(access.list(), is(empty()));
            assertThat(access.isBanned(pubkey), is(false));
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
        JdbcPubkeyAccess access = access(pool);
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
                assertThat("within the transaction", access.isAllowed(committed), is(true));
            });
            transaction().executeWithoutResult(status -> {
                access.allow(rolledBack, null);
                status.setRollbackOnly();
            });
        });

        assertThat(access.allowed(), contains(committed));
        assertThat(access.isAllowed(rolledBack), is(false));
    }

    // the connection is still bound, but nobody commits it anymore
    @Test
    void itShouldKeepWritesAfterTheTransactionEnded() {
        DataSource pool = noAutoCommit(dataSource);
        JdbcPubkeyAccess access = access(pool);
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
        JdbcPubkeyAccess access = access(new TransactionAwareDataSourceProxy(dataSource));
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
}
