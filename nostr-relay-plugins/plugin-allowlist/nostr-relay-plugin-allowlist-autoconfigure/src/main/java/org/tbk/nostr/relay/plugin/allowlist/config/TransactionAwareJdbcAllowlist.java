package org.tbk.nostr.relay.plugin.allowlist.config;

import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.tbk.nostr.relay.plugin.allowlist.jdbc.JdbcAllowlist;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;

/**
 * Writes join the caller's Spring transaction. When it ends, committed or rolled back, the in-memory list is read
 * from the table again, once per transaction: concurrent transactions on the same key cannot leave it stale, and a
 * write outside the transaction (e.g. of another transaction manager) is not lost on rollback.
 */
class TransactionAwareJdbcAllowlist extends JdbcAllowlist {

    TransactionAwareJdbcAllowlist(DataSource dataSource, Clock clock) {
        super(new TransactionAwareDataSourceProxy(dataSource), clock);
    }

    @Override
    protected void commit(Connection connection) throws SQLException {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            super.commit(connection);
        }
    }

    @Override
    protected void afterWrite(Runnable memoryChange) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            memoryChange.run();
            return;
        }
        Reload reload = new Reload(this);
        if (!TransactionSynchronizationManager.getSynchronizations().contains(reload)) {
            TransactionSynchronizationManager.registerSynchronization(reload);
        }
    }

    private record Reload(JdbcAllowlist allowlist) implements TransactionSynchronization {
        @Override
        public void afterCompletion(int status) {
            allowlist.reload();
        }
    }
}
