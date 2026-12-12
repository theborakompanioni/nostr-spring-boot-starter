package org.tbk.nostr.store.jdbc;

import org.tbk.nostr.store.QueryTimeoutException;
import org.tbk.nostr.store.StoreException;
import org.tbk.nostr.store.spi.StoreStatement;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.SQLTimeoutException;
import java.sql.Types;
import java.util.List;

final class JdbcStoreStatement implements StoreStatement {
    // SQL standard: "query_canceled", sent by postgres when a statement is cancelled
    private static final String QUERY_CANCELED_SQL_STATE = "57014";

    private final Connection connection;
    private final PreparedStatement statement;
    private ResultSet result;

    JdbcStoreStatement(Connection connection, PreparedStatement statement) {
        this.connection = connection;
        this.statement = statement;
    }

    void setQueryTimeout(int seconds) throws SQLException {
        statement.setQueryTimeout(seconds);
    }

    @Override
    public StoreStatement bindLong(int index, long value) {
        try {
            statement.setLong(index, value);
        } catch (SQLException e) {
            throw failed(e);
        }
        return this;
    }

    @Override
    public StoreStatement bindBytes(int index, byte[] value) {
        try {
            statement.setBytes(index, value);
        } catch (SQLException e) {
            throw failed(e);
        }
        return this;
    }

    @Override
    public StoreStatement bindText(int index, String value) {
        try {
            statement.setString(index, value);
        } catch (SQLException e) {
            throw failed(e);
        }
        return this;
    }

    @Override
    public StoreStatement bindNull(int index) {
        try {
            statement.setNull(index, Types.NULL);
        } catch (SQLException e) {
            throw failed(e);
        }
        return this;
    }

    @Override
    public StoreStatement bindBytesArray(int index, List<byte[]> values) {
        try {
            statement.setArray(index, connection.createArrayOf("bytea", values.toArray(new byte[0][])));
        } catch (SQLException e) {
            throw failed(e);
        }
        return this;
    }

    @Override
    public StoreStatement bindLongArray(int index, long[] values) {
        Long[] boxed = new Long[values.length];
        for (int i = 0; i < values.length; i++) {
            boxed[i] = values[i];
        }
        try {
            statement.setArray(index, connection.createArrayOf("int8", boxed));
        } catch (SQLException e) {
            throw failed(e);
        }
        return this;
    }

    @Override
    public boolean step() {
        try {
            if (result == null) {
                result = statement.executeQuery();
            }
            if (result.next()) {
                return true;
            }
        } catch (SQLException e) {
            reset();
            throw failed(e);
        }
        reset();
        return false;
    }

    @Override
    public long getLong(int column) {
        try {
            return result.getLong(column);
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    @Override
    public byte[] getBytes(int column) {
        try {
            return result.getBytes(column);
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    @Override
    public String getText(int column) {
        try {
            return result.getString(column);
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    @Override
    public boolean isNull(int column) {
        try {
            return result.getObject(column) == null;
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    @Override
    public int execute() {
        try {
            return statement.executeUpdate();
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    @Override
    public void reset() {
        if (result != null) {
            try {
                result.close();
            } catch (SQLException e) {
                // the result is gone either way
            } finally {
                result = null;
            }
        }
    }

    private static StoreException failed(SQLException e) {
        if (e instanceof SQLTimeoutException || QUERY_CANCELED_SQL_STATE.equals(e.getSQLState())) {
            return new QueryTimeoutException("Statement timed out: " + e.getMessage());
        }
        return new StoreException(e.getMessage(), e);
    }
}
