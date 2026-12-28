package org.tbk.nostr.relay.plugin.allowlist.jdbc;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.identity.SimpleSigner;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.*;

/**
 * What the database allowlist must do on every engine.
 */
public abstract class AbstractJdbcAllowlistTest {
    private static final Instant NOW = Instant.ofEpochSecond(1_700_000_000);

    private final AtomicReference<Instant> now = new AtomicReference<>(NOW);
    private final AtomicInteger connections = new AtomicInteger();

    private DataSource dataSource;

    /**
     * A new, empty database.
     */
    protected abstract DataSource newDatabase();

    protected abstract String migrations();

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
        AllowlistSchema.migrate(dataSource, migrations());
    }

    private JdbcAllowlist allowlist() {
        return new JdbcAllowlist(dataSource, clock);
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
        assertThat(count("SELECT count(*) FROM nostr_relay_plugin_allowlist"), is(0L));
        assertThat(count("SELECT count(*) FROM " + AllowlistSchema.HISTORY_TABLE + " WHERE version = '1'"), is(1L));
    }

    @Test
    void itShouldAllowNobodyIfEmpty() {
        assertThat(allowlist().isAllowed(key()), is(false));
    }

    @Test
    void itShouldAllowAndRemove() {
        JdbcAllowlist allowlist = allowlist();
        XonlyPublicKey pubkey = key();

        allowlist.allow(pubkey, "friend", null);
        assertThat(allowlist.isAllowed(pubkey), is(true));
        assertThat(allowlist().isAllowed(pubkey), is(true));

        allowlist.remove(pubkey);
        assertThat(allowlist.isAllowed(pubkey), is(false));
        assertThat(allowlist().isAllowed(pubkey), is(false));
    }

    @Test
    void itShouldHonourExpiry() {
        JdbcAllowlist allowlist = allowlist();
        XonlyPublicKey never = key();
        XonlyPublicKey future = key();
        XonlyPublicKey past = key();

        allowlist.allow(never, null, null);
        allowlist.allow(future, null, NOW.plusSeconds(60));
        allowlist.allow(past, null, NOW.minusSeconds(1));

        assertThat(allowlist.isAllowed(never), is(true));
        assertThat(allowlist.isAllowed(future), is(true));
        assertThat(allowlist.isAllowed(past), is(false));

        // expires while cached, without a reload
        now.set(NOW.plusSeconds(60));
        assertThat(allowlist.isAllowed(future), is(false));
        assertThat(allowlist.isAllowed(never), is(true));
    }

    @Test
    void itShouldUpsert() throws SQLException {
        JdbcAllowlist allowlist = allowlist();
        XonlyPublicKey pubkey = key();

        allowlist.allow(pubkey, "first", NOW.minusSeconds(1));
        allowlist.allow(pubkey, "second", null);

        assertThat(count("SELECT count(*) FROM nostr_relay_plugin_allowlist"), is(1L));
        assertThat(allowlist.list(), contains(new AllowlistEntry(pubkey, "second", NOW, null)));
        assertThat(allowlist.isAllowed(pubkey), is(true));
    }

    @Test
    void itShouldList() {
        JdbcAllowlist allowlist = allowlist();
        XonlyPublicKey first = key();
        allowlist.allow(first, "a", null);
        now.set(NOW.plusSeconds(1));
        XonlyPublicKey second = key();
        allowlist.allow(second, null, NOW.plusSeconds(100));

        assertThat(allowlist.list(), contains(
                new AllowlistEntry(first, "a", NOW, null),
                new AllowlistEntry(second, null, NOW.plusSeconds(1), NOW.plusSeconds(100))));
    }

    @Test
    void itShouldNotQueryOnLookup() {
        JdbcAllowlist allowlist = allowlist();
        XonlyPublicKey pubkey = key();
        allowlist.allow(pubkey, null, null);

        connections.set(0);
        for (int i = 0; i < 100; i++) {
            allowlist.isAllowed(pubkey);
            allowlist.isAllowed(key());
        }
        assertThat(connections.get(), is(0));
    }

    @Test
    void itShouldPickUpRowsAfterReload() throws SQLException {
        JdbcAllowlist allowlist = allowlist();
        XonlyPublicKey pubkey = key();
        execute("INSERT INTO nostr_relay_plugin_allowlist (pubkey, created_at) VALUES ('%s', %d)"
                .formatted(pubkey.value.toHex(), NOW.getEpochSecond()));

        assertThat(allowlist.isAllowed(pubkey), is(false));
        allowlist.reload();
        assertThat(allowlist.isAllowed(pubkey), is(true));
    }

    @Test
    void itShouldKeepTheListIfReloadFails() throws SQLException {
        JdbcAllowlist allowlist = allowlist();
        XonlyPublicKey pubkey = key();
        allowlist.allow(pubkey, null, null);

        execute("DROP TABLE nostr_relay_plugin_allowlist");
        allowlist.reload();

        assertThat(allowlist.isAllowed(pubkey), is(true));
    }

    @Test
    void itShouldSkipUnreadableRows() throws SQLException {
        JdbcAllowlist allowlist = allowlist();
        XonlyPublicKey pubkey = key();
        XonlyPublicKey uppercase = key();
        execute("INSERT INTO nostr_relay_plugin_allowlist (pubkey, created_at) VALUES ('npub1notahexkey', %d)"
                .formatted(NOW.getEpochSecond()));
        // not the form the list writes: it could not be removed
        execute("INSERT INTO nostr_relay_plugin_allowlist (pubkey, created_at) VALUES ('%s', %d)"
                .formatted(uppercase.value.toHex().toUpperCase(), NOW.getEpochSecond()));
        execute("INSERT INTO nostr_relay_plugin_allowlist (pubkey, created_at, expires_at) VALUES ('%s', %d, %d)"
                .formatted(key().value.toHex(), NOW.getEpochSecond(), Long.MAX_VALUE));
        execute("INSERT INTO nostr_relay_plugin_allowlist (pubkey, created_at) VALUES ('%s', %d)"
                .formatted(pubkey.value.toHex(), NOW.getEpochSecond()));

        allowlist.reload();

        assertThat(allowlist.isAllowed(pubkey), is(true));
        assertThat(allowlist.isAllowed(uppercase), is(false));
        assertThat(allowlist.list(), contains(new AllowlistEntry(pubkey, null, NOW, null)));
        assertThat(allowlist().isAllowed(pubkey), is(true));
    }

    @Test
    void itShouldKeepWritesOnConnectionsThatDoNotCommitByThemselves() {
        DataSource noAutoCommit = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{DataSource.class},
                (proxy, method, args) -> {
                    Object result = method.invoke(dataSource, args);
                    if (result instanceof Connection connection) {
                        connection.setAutoCommit(false);
                    }
                    return result;
                });
        JdbcAllowlist allowlist = new JdbcAllowlist(noAutoCommit, clock);
        XonlyPublicKey kept = key();
        XonlyPublicKey removed = key();

        allowlist.allow(kept, null, null);
        allowlist.allow(removed, null, null);
        allowlist.remove(removed);

        assertThat(allowlist().isAllowed(kept), is(true));
        assertThat(allowlist().isAllowed(removed), is(false));
    }
}
