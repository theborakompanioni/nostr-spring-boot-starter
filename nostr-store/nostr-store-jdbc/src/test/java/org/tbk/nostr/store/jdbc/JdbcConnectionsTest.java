package org.tbk.nostr.store.jdbc;

import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JdbcConnectionsTest {

    @Test
    void itShouldKeepOneConnectionPerPhysicalConnection() throws SQLException {
        Connection physical = mock(Connection.class);
        Connection pooled = mock(Connection.class);
        when(pooled.isWrapperFor(Connection.class)).thenReturn(true);
        when(pooled.unwrap(Connection.class)).thenReturn(physical);
        JdbcConnections connections = new JdbcConnections(0);

        assertThat(connections.of(pooled)).isSameAs(connections.of(physical)).isSameAs(connections.of(pooled));
        assertThat(connections.of(mock(Connection.class))).isNotSameAs(connections.of(physical));
    }

    @Test
    void itShouldForgetClosedConnections() throws SQLException {
        JdbcConnections connections = new JdbcConnections(0);
        Connection closed = mock(Connection.class);
        JdbcStoreConnection first = connections.of(closed);
        assertThat(connections.of(closed)).isSameAs(first);

        when(closed.isClosed()).thenReturn(true);
        // closed connections are looked for once there are many
        for (int i = 0; i < 16; i++) {
            connections.of(mock(Connection.class));
        }

        assertThat(connections.of(closed)).isNotSameAs(first);
    }
}
