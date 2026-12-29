package org.tbk.nostr.relay.plugin.allowlist.jdbc;

import fr.acinq.bitcoin.XonlyPublicKey;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.tbk.nostr.relay.plugin.allowlist.Allowlist;

import javax.annotation.Nullable;
import javax.sql.DataSource;
import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The allowlist in the table {@code nostr_relay_plugin_allowlist}. Lookups are served from memory: the table is
 * read on creation and by {@link #reload()}; {@link #allow} and {@link #remove} update both.
 *
 * <p>Writes join the caller's Spring transaction. When it ends, committed or rolled back, the table is read again,
 * once per transaction.
 *
 * <p>No lock is held while waiting for the database: the caller's transaction may hold what the others wait for.
 */
@Slf4j
public class JdbcAllowlist implements Allowlist {
    private final AllowlistTable table;
    private final Clock clock;

    // pubkey -> expiry (Instant.MAX for never)
    private volatile Map<XonlyPublicKey, Instant> entries;

    // reads and changes are numbered when they start: an older read never replaces a newer state
    private long lastVersion;
    private long entriesVersion;

    /**
     * Reads the table: fails if it cannot be read.
     */
    public JdbcAllowlist(DataSource dataSource, Clock clock) {
        this.table = new AllowlistTable(dataSource);
        this.clock = clock;
        try {
            this.entries = toMap(table.list());
        } catch (DataAccessException e) {
            throw new IllegalStateException("Could not read the allowlist: " + e.getMessage(), e);
        }
    }

    @Override
    public boolean isAllowed(XonlyPublicKey pubkey) {
        Instant expiresAt = entries.get(pubkey);
        return expiresAt != null && expiresAt.isAfter(clock.instant());
    }

    /**
     * Adds the key, or replaces its reason and expiry.
     *
     * @param expiresAt when the entry stops counting, {@code null} for never
     */
    public void allow(XonlyPublicKey pubkey, @Nullable String reason, @Nullable Instant expiresAt) {
        table.upsert(new AllowlistEntry(pubkey, reason, clock.instant(), expiresAt));
        Instant expiry = expiresAt == null ? Instant.MAX : Instant.ofEpochSecond(expiresAt.getEpochSecond());
        afterWrite(it -> it.put(pubkey, expiry));
    }

    public void remove(XonlyPublicKey pubkey) {
        table.delete(pubkey);
        afterWrite(it -> it.remove(pubkey));
    }

    /**
     * All entries of the table, oldest first, including expired ones. Unreadable rows (a pubkey that is not 64
     * lowercase hex characters) are skipped with a warning.
     */
    public List<AllowlistEntry> list() {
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
            Map<XonlyPublicKey, Instant> read = toMap(list());
            synchronized (this) {
                if (version > entriesVersion) {
                    entries = read;
                    entriesVersion = version;
                }
            }
        } catch (RuntimeException e) {
            log.warn("Could not reload the allowlist, keeping {} entries: {}", entries.size(), e.getMessage());
        }
    }

    private void afterWrite(Consumer<Map<XonlyPublicKey, Instant>> change) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            update(change);
            return;
        }
        Reload reload = new Reload(this);
        if (!TransactionSynchronizationManager.getSynchronizations().contains(reload)) {
            TransactionSynchronizationManager.registerSynchronization(reload);
        }
    }

    // the change counts even if the table cannot be read; reading it settles the order of overlapping writes
    private void update(Consumer<Map<XonlyPublicKey, Instant>> change) {
        synchronized (this) {
            Map<XonlyPublicKey, Instant> copy = new HashMap<>(entries);
            change.accept(copy);
            entries = Map.copyOf(copy);
            entriesVersion = ++lastVersion;
        }
        reload();
    }

    private static Map<XonlyPublicKey, Instant> toMap(List<AllowlistEntry> list) {
        Map<XonlyPublicKey, Instant> map = new HashMap<>();
        list.forEach(it -> map.put(it.pubkey(), it.expiresAt() == null ? Instant.MAX : it.expiresAt()));
        return Map.copyOf(map);
    }

    private record Reload(JdbcAllowlist allowlist) implements TransactionSynchronization {
        @Override
        public void afterCompletion(int status) {
            allowlist.reload();
        }
    }
}
