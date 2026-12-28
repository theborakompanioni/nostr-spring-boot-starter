package org.tbk.nostr.store.postgres;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.tbk.nostr.proto.Filter;
import org.tbk.nostr.store.QueryTimeoutException;
import org.tbk.nostr.store.StoreConfig;
import org.tbk.nostr.store.testing.TestEvents;

import java.sql.Connection;
import java.sql.Statement;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PostgresConnectionSourceTest {
    private static final StoreConfig CONFIG = StoreConfig.builder().build();

    private final PostgresTestSupport support = new PostgresTestSupport();

    @Test
    void itShouldCancelStatementsAtTheQueryTimeoutOfTheStore() throws Exception {
        support.createDatabase();
        StoreConfig config = StoreConfig.builder().queryTimeoutMs(1_000).build();
        try (PostgresEventStore store = support.openSameDatabase(config, PostgresStoreSettings.defaults().withLiveDelivery(false));
             Connection blocker = support.connect();
             Statement lock = blocker.createStatement()) {
            blocker.setAutoCommit(false);
            lock.execute("LOCK TABLE nostr_store_event IN ACCESS EXCLUSIVE MODE");

            long start = System.nanoTime();
            assertThatThrownBy(() -> store.query(Filter.newBuilder().build())).isInstanceOf(QueryTimeoutException.class);
            // not after the default of ten seconds
            assertThat(System.nanoTime() - start).isLessThan(8_000_000_000L);

            blocker.rollback();
            assertThat(store.query(Filter.newBuilder().build())).isEmpty();
        }
    }

    @Test
    void itShouldWorkOnAPoolThatDoesNotCommitByItself() {
        support.createDatabase();
        try (HikariDataSource pool = new HikariDataSource()) {
            pool.setDataSource(support.dataSource());
            pool.setMaximumPoolSize(2);
            pool.setAutoCommit(false);
            try (PostgresEventStore store = PostgresEventStores.open(pool, support::connect, CONFIG,
                    PostgresStoreSettings.defaults(), () -> {
                    })) {
                store.ingest(TestEvents.event(TestEvents.pubkey(), 1, 1_000, "note"));
                assertThat(store.query(Filter.newBuilder().build())).hasSize(1);

                // no connection goes back to the pool with a transaction left open
                assertThat(support.countRows("pg_stat_activity WHERE datname = current_database() AND state LIKE 'idle in transaction%'"))
                        .isZero();
            }
        }
    }
}
