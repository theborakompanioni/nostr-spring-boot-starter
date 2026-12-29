package org.tbk.nostr.relay.plugin.pubkeyaccess.jdbc;

import fr.acinq.bitcoin.ByteVector32;
import fr.acinq.bitcoin.XonlyPublicKey;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.UncategorizedSQLException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.tbk.nostr.relay.plugin.pubkeyaccess.PubkeyAccessEntry;
import org.tbk.nostr.relay.plugin.pubkeyaccess.PubkeyAccessEntry.Status;

import javax.annotation.Nullable;
import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The table {@code nostr_relay_plugin_pubkey_access}. Uses the connection of the caller's transaction, if it is one of
 * this datasource, else an own one: nobody would commit it at the end of another transaction.
 */
@Slf4j
class PubkeyAccessTable {

    private static final String SELECT = "SELECT pubkey, status, reason, updated_at FROM nostr_relay_plugin_pubkey_access";

    private static final String SELECT_OLDEST_FIRST = SELECT + " ORDER BY updated_at, pubkey";

    // changes nothing if the key is banned
    private static final String ALLOW = """
            INSERT INTO nostr_relay_plugin_pubkey_access (pubkey, status, reason, updated_at) VALUES (?, 'allowed', ?, ?)
            ON CONFLICT (pubkey) DO UPDATE SET reason = excluded.reason, updated_at = excluded.updated_at
            WHERE nostr_relay_plugin_pubkey_access.status = 'allowed'""";

    private static final String BAN = """
            INSERT INTO nostr_relay_plugin_pubkey_access (pubkey, status, reason, updated_at) VALUES (?, 'banned', ?, ?)
            ON CONFLICT (pubkey) DO UPDATE SET status = excluded.status, reason = excluded.reason, updated_at = excluded.updated_at""";

    private static final String UNALLOW = "DELETE FROM nostr_relay_plugin_pubkey_access WHERE pubkey = ? AND status = 'allowed'";

    private static final String UNBAN = "DELETE FROM nostr_relay_plugin_pubkey_access WHERE pubkey = ? AND status = 'banned'";

    private static final Pattern PUBKEY = Pattern.compile("[0-9a-f]{64}");

    private final DataSource dataSource;

    private final JdbcTemplate jdbc;

    PubkeyAccessTable(DataSource dataSource) {
        // transactions are bound to the target
        this.dataSource = dataSource instanceof TransactionAwareDataSourceProxy proxy
                ? proxy.getTargetDataSource()
                : dataSource;
        this.jdbc = new JdbcTemplate(this.dataSource);
    }

    /**
     * All entries, oldest first. Unreadable rows are skipped with a warning.
     */
    List<PubkeyAccessEntry> list() {
        return select(SELECT_OLDEST_FIRST);
    }

    /**
     * All entries as {@link #list()}, in any order: sorting takes most of the time in large tables.
     */
    List<PubkeyAccessEntry> listUnsorted() {
        return select(SELECT);
    }

    private List<PubkeyAccessEntry> select(String sql) {
        return execute(connection -> {
            List<PubkeyAccessEntry> result = new ArrayList<>();
            try (PreparedStatement statement = connection.prepareStatement(sql); ResultSet row = statement.executeQuery()) {
                while (row.next()) {
                    String pubkey = row.getString(1);
                    try {
                        result.add(toEntry(pubkey, row));
                    } catch (RuntimeException e) {
                        log.warn("Skipping unreadable pubkey access row '{}': {}", pubkey, e.getMessage());
                    }
                }
            }
            return result;
        });
    }

    private static PubkeyAccessEntry toEntry(String pubkey, ResultSet row) throws SQLException {
        // any other form could not be removed or replaced
        if (pubkey == null || !PUBKEY.matcher(pubkey).matches()) {
            throw new IllegalArgumentException("not 64 lowercase hex characters");
        }
        return new PubkeyAccessEntry(new XonlyPublicKey(ByteVector32.fromValidHex(pubkey)),
                toStatus(row.getString(2)),
                row.getString(3),
                Instant.ofEpochSecond(row.getLong(4)));
    }

    private static Status toStatus(@Nullable String value) {
        return switch (value) {
            case "allowed" -> Status.ALLOWED;
            case "banned" -> Status.BANNED;
            case null, default -> throw new IllegalArgumentException("unknown status: " + value);
        };
    }

    /**
     * @return {@code false} if the key is banned
     */
    boolean allow(XonlyPublicKey pubkey, @Nullable String reason, Instant now) {
        return write(ALLOW, pubkey.value.toHex(), reason, now.getEpochSecond()) > 0;
    }

    void ban(XonlyPublicKey pubkey, @Nullable String reason, Instant now) {
        write(BAN, pubkey.value.toHex(), reason, now.getEpochSecond());
    }

    void unallow(XonlyPublicKey pubkey) {
        write(UNALLOW, pubkey.value.toHex());
    }

    void unban(XonlyPublicKey pubkey) {
        write(UNBAN, pubkey.value.toHex());
    }

    private int write(String sql, Object... parameters) {
        return execute(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int i = 0; i < parameters.length; i++) {
                    statement.setObject(i + 1, parameters[i]);
                }
                return statement.executeUpdate();
            }
        });
    }

    /**
     * Whether writes are part of the caller's transaction, i.e. count when it is committed.
     */
    boolean isInTransaction() {
        return hasBoundConnection()
               && TransactionSynchronizationManager.isActualTransactionActive()
               // the connection stays bound for a while after the end of the transaction
               && TransactionSynchronizationManager.isSynchronizationActive();
    }

    private boolean hasBoundConnection() {
        return TransactionSynchronizationManager.hasResource(dataSource);
    }

    private <T> T execute(ConnectionCallback<T> action) {
        ConnectionCallback<T> committed = connection -> {
            T result = action.doInConnection(connection);
            // nobody else commits on pools without auto-commit
            if (!isInTransaction() && !connection.getAutoCommit()) {
                connection.commit();
            }
            return result;
        };
        if (hasBoundConnection()) {
            return jdbc.execute(committed);
        }
        // not with JdbcTemplate: it would bind the connection to a transaction of another datasource
        try (Connection connection = dataSource.getConnection()) {
            return committed.doInConnection(connection);
        } catch (SQLException e) {
            String task = "Accessing nostr_relay_plugin_pubkey_access";
            DataAccessException translated = jdbc.getExceptionTranslator().translate(task, null, e);
            throw translated != null ? translated : new UncategorizedSQLException(task, null, e);
        }
    }
}
