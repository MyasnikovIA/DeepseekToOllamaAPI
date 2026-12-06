package ru.miacomsoft.api.db;

import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.Set;

/**
 * Исполнитель SQL-запросов по именованному подключению DbRegistry.
 *
 * Особенности:
 *   - Соединение открывается на один запрос и закрывается (никакого пула).
 *   - SELECT-запросы ограничены: не более MAX_ROWS строк, не более
 *     MAX_CELL_CHARS символов в ячейке; суммарный объём результата
 *     ограничен MAX_RESULT_CHARS — излишек обрезается с пометкой.
 *   - Для не-SELECT запросов возвращается updateCount.
 *   - Параметр readOnly (для вызовов от LLM): запрещает INSERT/UPDATE/
 *     DELETE/CREATE/DROP/ALTER/TRUNCATE/MERGE/CALL/EXEC/COMMIT/ROLLBACK
 *     и подобные — чтобы модель не могла изменять данные.
 *   - Если JDBC-драйвер не найден в classpath — SQLException с явной
 *     подсказкой, какую зависимость добавить.
 */
public final class DbQueryExecutor {

    public static final int  MAX_ROWS          = 500;
    public static final int  MAX_CELL_CHARS    = 200;
    public static final int  QUERY_TIMEOUT_SEC = 30;
    public static final long MAX_RESULT_CHARS  = 256L * 1024;

    private DbQueryExecutor() {}

    // ============================================================
    //  Модель результата
    // ============================================================

    public static final class Result {
        public final boolean select;
        public final List<String> columns;
        public final List<List<String>> rows;
        public final int rowsAffected;
        public final boolean truncated;
        public final long elapsedMs;

        public Result(boolean select, List<String> columns, List<List<String>> rows,
                      int rowsAffected, boolean truncated, long elapsedMs) {
            this.select = select;
            this.columns = columns;
            this.rows = rows;
            this.rowsAffected = rowsAffected;
            this.truncated = truncated;
            this.elapsedMs = elapsedMs;
        }
    }

    // ============================================================
    //  Публичный API
    // ============================================================

    public static Result execute(DbConnectionInfo info, String sql, boolean readOnly) throws SQLException {
        if (info == null) throw new SQLException("no connection info");
        if (sql == null || sql.isBlank()) throw new SQLException("empty SQL");

        boolean select = isSelectLike(sql);

        if (readOnly && !select) {
            throw new SQLException("write statement rejected (readOnly=true): "
                    + firstWord(sql).toUpperCase(Locale.ROOT)
                    + " — LLM не имеет права изменять данные "
                    + "(см. config.json → allow_llm_db_write)");
        }

        ensureDriverLoaded(info.effectiveType());

        Properties props = new Properties();
        if (!info.user.isEmpty()) props.setProperty("user", info.user);
        if (!info.password.isEmpty()) props.setProperty("password", info.password);

        long t0 = System.currentTimeMillis();

        try (Connection conn = DriverManager.getConnection(info.url, props)) {
            conn.setAutoCommit(true);
            try (Statement st = conn.createStatement()) {
                st.setQueryTimeout(QUERY_TIMEOUT_SEC);

                if (select) {
                    return runSelect(st, sql, t0);
                } else {
                    int affected = st.executeUpdate(sql);
                    long elapsed = System.currentTimeMillis() - t0;
                    Log.info(LogSubsystem.CMD, "db[" + info.name + "] update: "
                            + affected + " row(s) in " + elapsed + " ms");
                    return new Result(false, List.of(), List.of(),
                            affected, false, elapsed);
                }
            }
        } catch (SQLException e) {
            Log.warn(LogSubsystem.CMD, "db[" + info.name + "] SQL error: " + e.getMessage()
                    + " | sql=" + truncateForLog(sql));
            throw e;
        }
    }

    // ============================================================
    //  Внутреннее
    // ============================================================

    private static Result runSelect(Statement st, String sql, long t0) throws SQLException {
        ResultSet rs = null;
        try {
            rs = st.executeQuery(sql);

            ResultSetMetaData md = rs.getMetaData();
            int colCount = md.getColumnCount();
            List<String> columns = new ArrayList<>(colCount);
            for (int i = 1; i <= colCount; i++) {
                String label = md.getColumnLabel(i);
                if (label == null || label.isBlank()) label = md.getColumnName(i);
                columns.add(label);
            }

            List<List<String>> rows = new ArrayList<>();
            boolean truncated = false;
            long budget = MAX_RESULT_CHARS;

            while (rs.next()) {
                if (rows.size() >= MAX_ROWS) { truncated = true; break; }
                List<String> row = new ArrayList<>(colCount);
                for (int i = 1; i <= colCount; i++) {
                    String v = rs.getString(i);
                    if (v == null) { row.add(null); continue; }
                    if (v.length() > MAX_CELL_CHARS) {
                        v = v.substring(0, MAX_CELL_CHARS) + "…";
                        truncated = true;
                    }
                    budget -= v.length();
                    row.add(v);
                }
                rows.add(row);
                if (budget <= 0) { truncated = true; break; }
            }

            long elapsed = System.currentTimeMillis() - t0;
            Log.info(LogSubsystem.CMD, "db select: " + rows.size() + " row(s) x "
                    + colCount + " col(s), " + elapsed + " ms"
                    + (truncated ? " [truncated]" : ""));
            return new Result(true, columns, rows, 0, truncated, elapsed);
        } finally {
            if (rs != null) try { rs.close(); } catch (SQLException ignored) {}
        }
    }

    private static void ensureDriverLoaded(String type) throws SQLException {
        String driverClass = switch (type == null ? "" : type.toLowerCase(Locale.ROOT)) {
            case "oracle"     -> "oracle.jdbc.OracleDriver";
            case "postgresql" -> "org.postgresql.Driver";
            case "sqlite"     -> "org.sqlite.JDBC";
            default            -> null;
        };
        if (driverClass == null) {
            // Пробуем «угадать» по префиксу URL — на случай, если type не задан.
            return;
        }
        try {
            Class.forName(driverClass);
        } catch (ClassNotFoundException e) {
            throw new SQLException("JDBC driver class not found on classpath: "
                    + driverClass + ". Добавьте соответствующую зависимость в pom.xml "
                    + "(postgresql / sqlite-jdbc / ojdbc11).", e);
        }
    }

    private static final Set<String> SELECT_KEYWORDS = Set.of(
            "SELECT", "WITH", "SHOW", "PRAGMA", "EXPLAIN", "DESCRIBE", "DESC", "VALUES"
    );

    public static boolean isSelectLike(String sql) {
        String w = firstWord(sql).toUpperCase(Locale.ROOT);
        return SELECT_KEYWORDS.contains(w);
    }

    private static String firstWord(String sql) {
        if (sql == null) return "";
        String s = sql.stripLeading();
        int i = 0;
        while (i < s.length() && !Character.isWhitespace(s.charAt(i))
                && s.charAt(i) != '(' && s.charAt(i) != ';') i++;
        return s.substring(0, i);
    }

    private static String truncateForLog(String sql) {
        if (sql == null) return "";
        String one = sql.replaceAll("\\s+", " ").trim();
        return one.length() > 200 ? one.substring(0, 200) + "…" : one;
    }
}