package org.tbk.nostr.store.benchmark;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * {@code dbsize}: reports the size of a SQLite or Postgres database in total, per table and per index.
 */
final class DbSizeCommand {

    private DbSizeCommand() {
        throw new UnsupportedOperationException();
    }

    static void run(Args args) throws IOException, SQLException {
        String reportFile = args.get("report");
        Map<String, Object> report = Reports.begin("dbsize", args);
        if (args.find("sqlite").isPresent()) {
            report.putAll(sqlite(args.get("sqlite")));
        } else {
            report.putAll(postgres(args.get("postgres"), args.get("user"), args.get("password")));
        }
        Console.info("total %,d bytes", report.get("totalBytes"));
        Reports.finish(report, reportFile);
    }

    private static Map<String, Object> sqlite(String file) throws IOException, SQLException {
        Path path = Path.of(file).toAbsolutePath();
        if (!Files.isRegularFile(path)) {
            throw new IllegalArgumentException("No such database file: " + path);
        }
        Path wal = Path.of(path + "-wal");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("engine", "sqlite");
        result.put("file", path.toString());
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path); Statement statement = connection.createStatement()) {
            long pageCount = queryLong(statement, "PRAGMA page_count");
            long pageSize = queryLong(statement, "PRAGMA page_size");
            result.put("totalBytes", pageCount * pageSize);
            result.put("pageCount", pageCount);
            result.put("pageSize", pageSize);
            result.put("freelistPages", queryLong(statement, "PRAGMA freelist_count"));
            result.put("fileBytes", Files.size(path));
            result.put("walFileBytes", Files.exists(wal) ? Files.size(wal) : 0);

            Map<String, Map<String, Object>> objects = new LinkedHashMap<>();
            try (ResultSet rows = statement.executeQuery("SELECT name, type, tbl_name FROM sqlite_schema WHERE type IN ('table', 'index') ORDER BY tbl_name, type DESC, name")) {
                while (rows.next()) {
                    Map<String, Object> object = new LinkedHashMap<>();
                    object.put("name", rows.getString(1));
                    object.put("type", rows.getString(2));
                    object.put("table", rows.getString(3));
                    objects.put(rows.getString(1), object);
                }
            }
            try (ResultSet rows = statement.executeQuery("SELECT name, sum(pgsize), count(*), sum(payload), sum(unused) FROM dbstat GROUP BY name")) {
                while (rows.next()) {
                    Map<String, Object> object = objects.computeIfAbsent(rows.getString(1), name -> {
                        Map<String, Object> other = new LinkedHashMap<>();
                        other.put("name", name);
                        other.put("type", "internal");
                        return other;
                    });
                    object.put("bytes", rows.getLong(2));
                    object.put("pages", rows.getLong(3));
                    object.put("payloadBytes", rows.getLong(4));
                    object.put("unusedBytes", rows.getLong(5));
                }
            }
            for (Map<String, Object> object : objects.values()) {
                if ("table".equals(object.get("type")) && object.containsKey("bytes")) {
                    object.put("rows", countRows(statement, quote(String.valueOf(object.get("name")))));
                }
            }
            result.put("objects", new ArrayList<>(objects.values()));
        }
        return result;
    }

    private static Map<String, Object> postgres(String url, String user, String password) throws SQLException {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("engine", "postgres");
        try (Connection connection = DriverManager.getConnection(url, user, password); Statement statement = connection.createStatement()) {
            result.put("totalBytes", queryLong(statement, "SELECT pg_database_size(current_database())"));
            result.put("walLsnBytes", queryLong(statement, "SELECT pg_wal_lsn_diff(pg_current_wal_lsn(), '0/0')::bigint"));
            result.put("serverVersion", connection.getMetaData().getDatabaseProductVersion());

            List<Map<String, Object>> objects = new ArrayList<>();
            String sql = """
                    SELECT c.relname,
                           CASE WHEN c.relkind IN ('i', 'I') THEN 'index' ELSE 'table' END,
                           COALESCE(t.relname, c.relname),
                           pg_relation_size(c.oid),
                           pg_table_size(c.oid),
                           pg_indexes_size(c.oid),
                           pg_total_relation_size(c.oid),
                           CASE WHEN c.reltoastrelid = 0 THEN 0 ELSE pg_total_relation_size(c.reltoastrelid) END
                    FROM pg_class c
                    JOIN pg_namespace n ON n.oid = c.relnamespace
                    LEFT JOIN pg_index i ON i.indexrelid = c.oid
                    LEFT JOIN pg_class t ON t.oid = i.indrelid
                    WHERE n.nspname = 'public' AND c.relkind IN ('r', 'p', 'm', 'i', 'I')
                    ORDER BY 3, 2 DESC, 1""";
            try (ResultSet rows = statement.executeQuery(sql)) {
                while (rows.next()) {
                    boolean table = "table".equals(rows.getString(2));
                    Map<String, Object> object = new LinkedHashMap<>();
                    object.put("name", rows.getString(1));
                    object.put("type", rows.getString(2));
                    object.put("table", rows.getString(3));
                    object.put("bytes", rows.getLong(4));
                    if (table) {
                        object.put("tableBytes", rows.getLong(5));
                        object.put("indexesBytes", rows.getLong(6));
                        object.put("totalBytes", rows.getLong(7));
                        object.put("toastBytes", rows.getLong(8));
                    }
                    objects.add(object);
                }
            }
            for (Map<String, Object> object : objects) {
                if ("table".equals(object.get("type"))) {
                    object.put("rows", countRows(statement, "public." + quote(String.valueOf(object.get("name")))));
                }
            }
            result.put("objects", objects);
        }
        return result;
    }

    @SuppressFBWarnings(
            value = {"SQL_INJECTION_JDBC", "SQL_NONCONSTANT_STRING_PASSED_TO_EXECUTE"},
            justification = "table names are read from the catalog and quoted")
    private static long countRows(Statement statement, String quotedTable) throws SQLException {
        try (ResultSet rows = statement.executeQuery("SELECT count(*) FROM " + quotedTable)) {
            rows.next();
            return rows.getLong(1);
        }
    }

    @SuppressFBWarnings(value = "SQL_INJECTION_JDBC", justification = "statements are constants of this class")
    private static long queryLong(Statement statement, String sql) throws SQLException {
        try (ResultSet rows = statement.executeQuery(sql)) {
            if (!rows.next()) {
                throw new SQLException("No result: " + sql);
            }
            return rows.getLong(1);
        }
    }

    private static String quote(String identifier) {
        return '"' + identifier.replace("\"", "\"\"") + '"';
    }
}
