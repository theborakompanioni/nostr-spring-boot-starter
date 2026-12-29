package org.tbk.nostr.relay.plugin.pubkeyaccess.jdbc;

import com.zaxxer.hikari.HikariDataSource;
import fr.acinq.bitcoin.XonlyPublicKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.tbk.nostr.identity.SimpleSigner;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class SqliteJdbcPubkeyAccessTest extends AbstractJdbcPubkeyAccessTest {

    @TempDir
    Path directory;

    private HikariDataSource dataSource;

    @Override
    protected DataSource newDatabase() {
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl("jdbc:sqlite:" + directory.resolve("pubkey-access.db"));
        dataSource.setMaximumPoolSize(1);
        return dataSource;
    }

    @AfterEach
    void close() {
        dataSource.close();
    }

    // the transaction holds the only connection, which the reload waits for
    @Test
    void itShouldWriteInATransactionWhileAReloadWaitsForTheConnection() throws Exception {
        JdbcPubkeyAccess access = new JdbcPubkeyAccess(dataSource, Clock.systemUTC());
        TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
        XonlyPublicKey pubkey = SimpleSigner.random().getPublicKey();

        CompletableFuture<Void> reload = assertTimeoutPreemptively(Duration.ofSeconds(5), () -> transaction.execute(status -> {
            CompletableFuture<Void> waiting = CompletableFuture.runAsync(access::reload);
            while (dataSource.getHikariPoolMXBean().getThreadsAwaitingConnection() == 0) {
                Thread.onSpinWait();
            }
            access.allow(pubkey, null);
            return waiting;
        }));
        reload.get(5, TimeUnit.SECONDS);

        assertThat(access.isAllowed(pubkey), is(true));
    }
}
