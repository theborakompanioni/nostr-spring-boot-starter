package org.tbk.nostr.relay.plugin.allowlist.jdbc;

import fr.acinq.bitcoin.ByteVector32;
import fr.acinq.bitcoin.XonlyPublicKey;
import lombok.extern.slf4j.Slf4j;
import org.tbk.nostr.relay.plugin.allowlist.Allowlist;

import javax.annotation.Nullable;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * The allowlist in the table {@code nostr_relay_plugin_allowlist}. Lookups are served from memory: the table is
 * read on creation and by {@link #reload()}; {@link #allow} and {@link #remove} update both.
 */
@Slf4j
public class JdbcAllowlist implements Allowlist {
    private static final String SELECT = "SELECT pubkey, reason, created_at, expires_at FROM nostr_relay_plugin_allowlist ORDER BY created_at, pubkey";
    private static final String UPSERT = """
            INSERT INTO nostr_relay_plugin_allowlist (pubkey, reason, created_at, expires_at) VALUES (?, ?, ?, ?)
            ON CONFLICT (pubkey) DO UPDATE SET reason = excluded.reason, expires_at = excluded.expires_at""";
    private static final String DELETE = "DELETE FROM nostr_relay_plugin_allowlist WHERE pubkey = ?";
    private static final Pattern PUBKEY = Pattern.compile("[0-9a-f]{64}");

    private final DataSource dataSource;
    private final Clock clock;

    // pubkey -> expiry (Instant.MAX for never)
    private volatile Map<XonlyPublicKey, Instant> entries;

    /**
     * Reads the table: fails if it cannot be read.
     */
    public JdbcAllowlist(DataSource dataSource, Clock clock) {
        this.dataSource = dataSource;
        this.clock = clock;
        try {
            this.entries = toMap(list());
        } catch (IllegalStateException e) {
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
    public synchronized void allow(XonlyPublicKey pubkey, @Nullable String reason, @Nullable Instant expiresAt) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement upsert = connection.prepareStatement(UPSERT)) {
            upsert.setString(1, pubkey.value.toHex());
            upsert.setString(2, reason);
            upsert.setLong(3, clock.instant().getEpochSecond());
            if (expiresAt == null) {
                upsert.setNull(4, Types.BIGINT);
            } else {
                upsert.setLong(4, expiresAt.getEpochSecond());
            }
            upsert.executeUpdate();
            commit(connection);
        } catch (SQLException e) {
            throw new IllegalStateException("Could not allow " + pubkey.value.toHex() + ": " + e.getMessage(), e);
        }
        Instant expiry = expiresAt == null ? Instant.MAX : Instant.ofEpochSecond(expiresAt.getEpochSecond());
        afterWrite(() -> update(copy -> copy.put(pubkey, expiry)));
    }

    public synchronized void remove(XonlyPublicKey pubkey) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement delete = connection.prepareStatement(DELETE)) {
            delete.setString(1, pubkey.value.toHex());
            delete.executeUpdate();
            commit(connection);
        } catch (SQLException e) {
            throw new IllegalStateException("Could not remove " + pubkey.value.toHex() + ": " + e.getMessage(), e);
        }
        afterWrite(() -> update(copy -> copy.remove(pubkey)));
    }

    /**
     * Commits a write on a connection that does not commit by itself. Overridden where the caller's transaction
     * commits.
     */
    protected void commit(Connection connection) throws SQLException {
        if (!connection.getAutoCommit()) {
            connection.commit();
        }
    }

    /**
     * Runs the change of the in-memory list after a write to the table: at once, unless overridden (e.g. to
     * {@link #reload()} when a surrounding transaction ends).
     */
    protected void afterWrite(Runnable memoryChange) {
        memoryChange.run();
    }

    private synchronized void update(Consumer<Map<XonlyPublicKey, Instant>> change) {
        Map<XonlyPublicKey, Instant> copy = new HashMap<>(entries);
        change.accept(copy);
        entries = Map.copyOf(copy);
    }

    /**
     * All entries of the table, oldest first, including expired ones. Unreadable rows (a pubkey that is not 64
     * lowercase hex characters) are skipped with a warning.
     */
    public List<AllowlistEntry> list() {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement select = connection.prepareStatement(SELECT);
             ResultSet rows = select.executeQuery()) {
            List<AllowlistEntry> result = new ArrayList<>();
            while (rows.next()) {
                try {
                    String pubkey = rows.getString(1);
                    // any other form could not be removed or replaced
                    if (pubkey == null || !PUBKEY.matcher(pubkey).matches()) {
                        throw new IllegalArgumentException("not 64 lowercase hex characters");
                    }
                    long expiresAt = rows.getLong(4);
                    Instant expiry = rows.wasNull() ? null : Instant.ofEpochSecond(expiresAt);
                    result.add(new AllowlistEntry(new XonlyPublicKey(ByteVector32.fromValidHex(pubkey)),
                            rows.getString(2), Instant.ofEpochSecond(rows.getLong(3)), expiry));
                } catch (RuntimeException e) {
                    log.warn("Skipping unreadable allowlist row '{}': {}", rows.getString(1), e.getMessage());
                }
            }
            return result;
        } catch (SQLException e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }

    /**
     * Reads the table again, e.g. for changes of other processes. On failure, the previous entries are kept.
     */
    public synchronized void reload() {
        try {
            entries = toMap(list());
        } catch (RuntimeException e) {
            log.warn("Could not reload the allowlist, keeping {} entries: {}", entries.size(), e.getMessage());
        }
    }

    private static Map<XonlyPublicKey, Instant> toMap(List<AllowlistEntry> list) {
        Map<XonlyPublicKey, Instant> map = new HashMap<>();
        list.forEach(it -> map.put(it.pubkey(), it.expiresAt() == null ? Instant.MAX : it.expiresAt()));
        return Map.copyOf(map);
    }
}
