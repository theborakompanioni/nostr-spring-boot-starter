package org.tbk.nostr.store.config;

import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LimitedDataSourceTest {

    private static HikariDataSource pool(int size) {
        HikariDataSource pool = new HikariDataSource();
        pool.setJdbcUrl("jdbc:sqlite::memory:");
        pool.setMaximumPoolSize(size);
        return pool;
    }

    @Test
    void itShouldLeaveHalfOfThePool() throws SQLException {
        try (HikariDataSource one = pool(1); HikariDataSource ten = pool(10)) {
            assertThat(Pools.limit(one, null).maxConnections()).isEqualTo(1);
            assertThat(Pools.limit(ten, null).maxConnections()).isEqualTo(5);
            assertThat(Pools.limit(ten, 7).maxConnections()).isEqualTo(7);
        }
    }

    @Test
    void itShouldNotTakeMoreConnections() throws SQLException {
        try (HikariDataSource pool = pool(3)) {
            LimitedDataSource limited = new LimitedDataSource(pool, 2, 50);

            Connection first = limited.getConnection();
            try (Connection ignored = limited.getConnection()) {
                assertThatThrownBy(limited::getConnection)
                        .isInstanceOf(SQLTransientConnectionException.class)
                        .hasMessageContaining("org.tbk.nostr.store.max-connections=2");
                assertThat(pool.getHikariPoolMXBean().getActiveConnections()).isEqualTo(2);

                first.close();
                first.close();
                try (Connection again = limited.getConnection()) {
                    assertThat(again.isValid(1)).isTrue();
                    // closing twice gave back one
                    assertThatThrownBy(limited::getConnection).isInstanceOf(SQLTransientConnectionException.class);
                }
            }
        }
    }

    @Test
    void itShouldGiveBackWhatCouldNotBeOpened() {
        HikariDataSource closed = pool(1);
        closed.close();
        LimitedDataSource limited = new LimitedDataSource(closed, 1, 50);
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(limited::getConnection).hasMessageContaining("closed");
        }
    }
}
