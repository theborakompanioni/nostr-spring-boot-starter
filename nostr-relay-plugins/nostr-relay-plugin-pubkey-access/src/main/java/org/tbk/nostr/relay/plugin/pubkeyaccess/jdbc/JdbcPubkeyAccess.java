package org.tbk.nostr.relay.plugin.pubkeyaccess.jdbc;

import fr.acinq.bitcoin.XonlyPublicKey;
import org.springframework.dao.DataAccessException;
import org.tbk.nostr.relay.plugin.PubkeyAccessManager;
import org.tbk.nostr.relay.plugin.jdbc.PluginReads;
import org.tbk.nostr.relay.plugin.pubkeyaccess.PubkeyAccessEntry;
import org.tbk.nostr.relay.plugin.pubkeyaccess.PubkeyAccessEntry.Status;

import javax.annotation.Nullable;
import javax.sql.DataSource;
import java.time.Clock;
import java.util.List;

/**
 * Allowed and banned keys in the table {@code nostr_relay_plugin_pubkey_access}. Every lookup is a query by primary key:
 * changes count at once, also those of other processes. Fails with a {@link DataAccessException} if the table cannot be
 * accessed.
 *
 * <p>Joins the caller's Spring transaction if it is one of the same datasource. All other writes are committed at once,
 * also within a transaction of another datasource. There, a connection of this datasource that other code has bound to
 * the transaction is used nevertheless: without auto-commit, the write is lost. JTA transactions are not supported.
 */
public class JdbcPubkeyAccess implements PubkeyAccessManager {

    private final PubkeyAccessTable table;

    private final Clock clock;

    /**
     * Reads and writes through the datasource. Fails if the table cannot be read.
     */
    public JdbcPubkeyAccess(DataSource dataSource, Clock clock) {
        this(dataSource, PluginReads.of(dataSource), clock);
    }

    /**
     * Writes through the datasource, and reads through {@code reads}. Fails if the table cannot be read.
     */
    public JdbcPubkeyAccess(DataSource dataSource, PluginReads reads, Clock clock) {
        this.table = new PubkeyAccessTable(dataSource, reads);
        this.clock = clock;
        try {
            table.requireReadable();
        } catch (DataAccessException e) {
            throw new IllegalStateException("Could not read the allowed and banned pubkeys: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean isAllowed(XonlyPublicKey key) {
        return table.find(key) == Status.ALLOWED;
    }

    @Override
    public boolean isBanned(XonlyPublicKey key) {
        return table.find(key) == Status.BANNED;
    }

    /**
     * Read in batches: no connection is held in between.
     */
    @Override
    public Iterable<XonlyPublicKey> allowed() {
        return () -> table.allowed().iterator();
    }

    @Override
    public boolean allow(XonlyPublicKey key, @Nullable String reason) {
        return table.allow(key, reason, clock.instant());
    }

    @Override
    public void unallow(XonlyPublicKey key) {
        table.unallow(key);
    }

    @Override
    public void ban(XonlyPublicKey key, @Nullable String reason) {
        table.ban(key, reason, clock.instant());
    }

    @Override
    public void unban(XonlyPublicKey key) {
        table.unban(key);
    }

    /**
     * All entries of the table, oldest first. Unreadable rows (e.g. a pubkey that is not 64 lowercase hex characters)
     * are skipped with a warning.
     */
    public List<PubkeyAccessEntry> list() {
        return table.list();
    }
}
