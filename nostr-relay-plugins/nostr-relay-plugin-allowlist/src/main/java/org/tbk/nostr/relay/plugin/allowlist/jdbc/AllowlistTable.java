package org.tbk.nostr.relay.plugin.allowlist.jdbc;

import fr.acinq.bitcoin.ByteVector32;
import fr.acinq.bitcoin.XonlyPublicKey;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import javax.sql.DataSource;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The table {@code nostr_relay_plugin_allowlist}. Writes join the caller's Spring transaction, if there is one.
 */
@Slf4j
class AllowlistTable {
    private static final String SELECT = "SELECT pubkey, reason, created_at, expires_at FROM nostr_relay_plugin_allowlist ORDER BY created_at, pubkey";
    private static final String UPSERT = """
            INSERT INTO nostr_relay_plugin_allowlist (pubkey, reason, created_at, expires_at) VALUES (?, ?, ?, ?)
            ON CONFLICT (pubkey) DO UPDATE SET reason = excluded.reason, expires_at = excluded.expires_at""";
    private static final String DELETE = "DELETE FROM nostr_relay_plugin_allowlist WHERE pubkey = ?";
    private static final Pattern PUBKEY = Pattern.compile("[0-9a-f]{64}");

    private final JdbcTemplate jdbc;

    AllowlistTable(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    /**
     * All entries, oldest first. Unreadable rows are skipped with a warning.
     */
    List<AllowlistEntry> list() {
        List<AllowlistEntry> result = new ArrayList<>();
        jdbc.query(SELECT, row -> {
            String pubkey = row.getString(1);
            try {
                result.add(toEntry(pubkey, row));
            } catch (RuntimeException e) {
                log.warn("Skipping unreadable allowlist row '{}': {}", pubkey, e.getMessage());
            }
        });
        return result;
    }

    private static AllowlistEntry toEntry(String pubkey, ResultSet row) throws SQLException {
        // any other form could not be removed or replaced
        if (pubkey == null || !PUBKEY.matcher(pubkey).matches()) {
            throw new IllegalArgumentException("not 64 lowercase hex characters");
        }
        long expiresAt = row.getLong(4);
        Instant expiry = row.wasNull() ? null : Instant.ofEpochSecond(expiresAt);
        return new AllowlistEntry(new XonlyPublicKey(ByteVector32.fromValidHex(pubkey)),
                row.getString(2), Instant.ofEpochSecond(row.getLong(3)), expiry);
    }

    /**
     * Adds the entry, or replaces the reason and expiry of an existing one.
     */
    void upsert(AllowlistEntry entry) {
        write(UPSERT, statement -> {
            statement.setString(1, entry.pubkey().value.toHex());
            statement.setString(2, entry.reason());
            statement.setLong(3, entry.createdAt().getEpochSecond());
            if (entry.expiresAt() == null) {
                statement.setNull(4, Types.BIGINT);
            } else {
                statement.setLong(4, entry.expiresAt().getEpochSecond());
            }
        });
    }

    void delete(XonlyPublicKey pubkey) {
        write(DELETE, statement -> statement.setString(1, pubkey.value.toHex()));
    }

    private void write(String sql, PreparedStatementSetter parameters) {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                parameters.setValues(statement);
                statement.executeUpdate();
            }
            // nobody else commits on pools without auto-commit
            if (!connection.getAutoCommit() && !TransactionSynchronizationManager.isActualTransactionActive()) {
                connection.commit();
            }
            return null;
        });
    }
}
