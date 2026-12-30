package org.tbk.nostr.relay.plugin.pubkeyaccess.jdbc;

import fr.acinq.bitcoin.XonlyPublicKey;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.tbk.nostr.relay.plugin.PubkeyAccessManager;
import org.tbk.nostr.relay.plugin.pubkeyaccess.PubkeyAccessEntry;
import org.tbk.nostr.relay.plugin.pubkeyaccess.PubkeyAccessEntry.Status;

import javax.annotation.Nullable;
import javax.sql.DataSource;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Allowed and banned keys in the table {@code nostr_relay_plugin_pubkey_access}. Lookups are served from memory: the
 * table is read on creation and by {@link #reload()}; writes update both.
 *
 * <p>Writes join the caller's Spring transaction if it is one of the same datasource. When it ends, committed or rolled
 * back, the table is read again, once per transaction. All other writes are committed at once, also within a transaction
 * of another datasource. There, a connection of this datasource that other code has bound to the transaction is used
 * nevertheless: without auto-commit, the write is lost. JTA transactions are not supported.
 *
 * <p>No lock is held while waiting for the database: the caller's transaction may hold what the others wait for.
 */
@Slf4j
public class JdbcPubkeyAccess implements PubkeyAccessManager {

    private final PubkeyAccessTable table;

    private final Clock clock;

    private volatile Map<XonlyPublicKey, Status> entries;

    // reads and changes are numbered when they start: an older read never replaces a newer state
    private long lastVersion;

    private long entriesVersion;

    /**
     * Reads the table: fails if it cannot be read.
     */
    public JdbcPubkeyAccess(DataSource dataSource, Clock clock) {
        this.table = new PubkeyAccessTable(dataSource);
        this.clock = clock;
        try {
            this.entries = toMap(table.listUnsorted());
        } catch (DataAccessException e) {
            throw new IllegalStateException("Could not read the allowed and banned pubkeys: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean isAllowed(XonlyPublicKey key) {
        return entries.get(key) == Status.ALLOWED;
    }

    @Override
    public boolean isBanned(XonlyPublicKey key) {
        return entries.get(key) == Status.BANNED;
    }

    @Override
    public Iterable<XonlyPublicKey> allowed() {
        // not copied: the map is replaced, never changed
        Map<XonlyPublicKey, Status> current = entries;
        return () -> current.entrySet().stream()
                .filter(it -> it.getValue() == Status.ALLOWED)
                .map(Map.Entry::getKey)
                .iterator();
    }

    @Override
    public boolean allow(XonlyPublicKey key, @Nullable String reason) {
        long before = entriesVersion();
        boolean allowed = table.allow(key, reason, clock.instant());
        // the ban may be one of another process
        afterWrite(before, key, it -> it.put(key, allowed ? Status.ALLOWED : Status.BANNED));
        return allowed;
    }

    @Override
    public void unallow(XonlyPublicKey key) {
        long before = entriesVersion();
        table.unallow(key);
        afterWrite(before, key, it -> it.remove(key, Status.ALLOWED));
    }

    @Override
    public void ban(XonlyPublicKey key, @Nullable String reason) {
        long before = entriesVersion();
        table.ban(key, reason, clock.instant());
        afterWrite(before, key, it -> it.put(key, Status.BANNED));
    }

    @Override
    public void unban(XonlyPublicKey key) {
        long before = entriesVersion();
        table.unban(key);
        afterWrite(before, key, it -> it.remove(key, Status.BANNED));
    }

    /**
     * All entries of the table, oldest first. Unreadable rows (e.g. a pubkey that is not 64 lowercase hex characters)
     * are skipped with a warning.
     */
    public List<PubkeyAccessEntry> list() {
        return table.list();
    }

    /**
     * Reads the table again, e.g. for changes of other processes. On failure, the previous entries are kept.
     */
    public void reload() {
        long version;
        synchronized (this) {
            version = ++lastVersion;
        }
        try {
            Map<XonlyPublicKey, Status> read = toMap(table.listUnsorted());
            synchronized (this) {
                if (version > entriesVersion) {
                    entries = read;
                    entriesVersion = version;
                }
            }
        } catch (RuntimeException e) {
            log.warn("Could not reload the allowed and banned pubkeys, keeping {} entries: {}", entries.size(), e.getMessage());
        }
    }

    private void afterWrite(long before, XonlyPublicKey key, Consumer<Map<XonlyPublicKey, Status>> change) {
        if (!table.isInTransaction()) {
            update(before, key, change);
            return;
        }
        Reload reload = new Reload(this);
        if (!TransactionSynchronizationManager.getSynchronizations().contains(reload)) {
            TransactionSynchronizationManager.registerSynchronization(reload);
        }
    }

    private synchronized long entriesVersion() {
        return entriesVersion;
    }

    // the change counts even if the table cannot be read; reading it settles the order of overlapping writes
    private void update(long before, XonlyPublicKey key, Consumer<Map<XonlyPublicKey, Status>> change) {
        synchronized (this) {
            // a ban that came in since the write started may be the later one
            boolean keepBan = entriesVersion != before && isBanned(key);
            if (!keepBan) {
                Map<XonlyPublicKey, Status> copy = new HashMap<>(entries);
                change.accept(copy);
                entries = Map.copyOf(copy);
            }
            entriesVersion = ++lastVersion;
        }
        reload();
    }

    private static Map<XonlyPublicKey, Status> toMap(List<PubkeyAccessEntry> list) {
        return list.stream().collect(Collectors.toUnmodifiableMap(PubkeyAccessEntry::pubkey, PubkeyAccessEntry::status));
    }

    private record Reload(JdbcPubkeyAccess access) implements TransactionSynchronization {
        @Override
        public void afterCompletion(int status) {
            access.reload();
        }
    }
}
