package org.tbk.nostr.example.relay;

import org.hibernate.resource.jdbc.spi.StatementInspector;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Captures all SQL statements issued by hibernate (for tests only).
 */
public class CapturingStatementInspector implements StatementInspector {

    private static final List<String> statements = new CopyOnWriteArrayList<>();

    public static List<String> statements() {
        return List.copyOf(statements);
    }

    public static void clear() {
        statements.clear();
    }

    @Override
    public String inspect(String sql) {
        statements.add(sql);
        return sql;
    }
}
