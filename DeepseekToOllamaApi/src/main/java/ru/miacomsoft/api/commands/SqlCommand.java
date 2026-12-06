package ru.miacomsoft.api.commands;

import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.db.DbConnectionInfo;
import ru.miacomsoft.api.db.DbQueryExecutor;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.io.IOException;
import java.sql.SQLException;
import java.util.List;
import java.util.Locale;

public class SqlCommand implements ContextExpander {

    private static final ThreadLocal<Boolean> FROM_LLM = new ThreadLocal<>();

    static void markFromLlm()      { FROM_LLM.set(Boolean.TRUE); }
    static void clearFromLlm()     { FROM_LLM.remove(); }
    static boolean isFromLlm()     { return Boolean.TRUE.equals(FROM_LLM.get()); }

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT).trim();
        return lower.equals("sql") || lower.equals("sql:") || lower.startsWith("sql:") || lower.startsWith("sql+:");
    }

    @Override
    public boolean allowedForLlm() {
        return AppConfig.current().allowLlmDb;
    }

    @Override
    public boolean isTerminal(String input) {
        String lower = input.toLowerCase(Locale.ROOT).trim();
        return !lower.contains("sql+"); // По умолчанию останавливаемся, если нет '+'
    }

    @Override
    public String expand(String input) throws IOException {
        if (input == null) throw new IOException("empty input");

        int colonIdx = input.indexOf(':');
        if (colonIdx == -1) throw new IOException("invalid input: missing ':'");

        String raw = input.substring(colonIdx + 1).trim();
        if (raw.isEmpty()) {
            throw new IOException("usage: `sql:<name> <SQL...>`.");
        }

        int nameEnd = 0;
        while (nameEnd < raw.length() && !Character.isWhitespace(raw.charAt(nameEnd))) nameEnd++;
        String connName = raw.substring(0, nameEnd);
        String sql = nameEnd < raw.length() ? raw.substring(nameEnd).trim() : "";

        if (sql.isEmpty()) {
            throw new IOException("no SQL provided for connection `" + connName + "`.");
        }

        // === САНИТАЙЗЕР: убираем кавычки по краям ===
        if (sql.startsWith("\"") && sql.endsWith("\"")) {
            sql = sql.substring(1, sql.length() - 1).trim();
        } else if (sql.startsWith("\"") || sql.startsWith("'")) {
            sql = sql.substring(1).trim();
        } else if (sql.endsWith("\"")) {
            sql = sql.substring(0, sql.length() - 1).trim();
        }

        // === САНИТАЙЗЕР: удаляем SQL-комментарии, которые ломают запрос при склейке в одну строку ===
        sql = stripSqlComments(sql);

        DbConnectionInfo info = DbRegistry.get(connName);
        if (info == null) {
            throw new IOException(unknownConnectionHint(connName, sql));
        }

        RuntimeState.setLastDbConnection(info.name);

        boolean fromLlm = isFromLlm();
        boolean readOnly = fromLlm && !AppConfig.current().allowLlmDbWrite;

        Log.info(LogSubsystem.CMD, "sql[" + connName + "]: fromLlm=" + fromLlm + ", readOnly=" + readOnly + ", sql=" + truncateForLog(sql));

        try {
            DbQueryExecutor.Result res = DbQueryExecutor.execute(info, sql, readOnly);
            return formatResultBlock(info, sql, res);
        } catch (SQLException e) {
            String msg = "SQL error on `" + connName + "`: " + e.getMessage();
            Log.warn(LogSubsystem.CMD, msg);
            throw new IOException(msg);
        }
    }

    /**
     * Удаляет комментарии из SQL, чтобы они не ломали запрос при передаче в одну строку.
     */
    private static String stripSqlComments(String sql) {
        if (sql == null) return null;
        // 1. Удаляем блочные комментарии /* ... */
        String noBlock = sql.replaceAll("(?s)/\\*.*?\\*/", " ");
        // 2. Удаляем строчные комментарии -- ...
        String noLine = noBlock.replaceAll("(?m)--.*$", "");
        // 3. Схлопываем лишние пробелы и переносы строк
        return noLine.replaceAll("\\s+", " ").trim();
    }

    @Override
    public String getName() { return "sql:<name> <SQL> | sql+:<name> <SQL>"; }

    @Override
    public String getDescription() {
        return "Execute a SQL query against a named database connection. "
                + "`sql:` only prints the table. `sql+:` also sends the table to the LLM for analysis.";
    }

    private static String unknownConnectionHint(String connName, String sql) {
        StringBuilder sb = new StringBuilder();
        sb.append("❌ Connection `").append(connName).append("` not found.\n");
        List<DbConnectionInfo> known = DbRegistry.list();
        if (!known.isEmpty()) {
            sb.append("Known connections: ");
            for (int i = 0; i < known.size(); i++) {
                if (i > 0) sb.append(", ");
                sb.append(known.get(i).name);
            }
            sb.append("\n");
        }
        sb.append("\nCreate it with: `db: add ").append(connName).append(" <type> <url> user=... password=...`\n");
        return sb.toString();
    }

    public static String formatResultBlock(DbConnectionInfo info, String sql, DbQueryExecutor.Result res) {
        StringBuilder sb = new StringBuilder();
        sb.append("=== SQL START ===\n");
        sb.append("connection: ").append(info.name).append(" (").append(info.effectiveType()).append(")\n");
        sb.append("query: ").append(oneLine(sql, 500)).append("\n");
        sb.append("elapsed_ms: ").append(res.elapsedMs).append("\n");

        if (res.select) {
            sb.append("rows: ").append(res.rows.size()).append("\n");
            if (res.truncated) {
                sb.append("truncated: true (limits: ")
                        .append(DbQueryExecutor.MAX_ROWS).append(" rows / ")
                        .append(DbQueryExecutor.MAX_CELL_CHARS).append(" chars/cell)\n");
            }
            sb.append("\n");

            if (!res.columns.isEmpty()) {
                sb.append("|");
                for (String col : res.columns) {
                    sb.append(" ").append(escapeTable(col)).append(" |");
                }
                sb.append("\n|");
                for (int i = 0; i < res.columns.size(); i++) {
                    sb.append("---|");
                }
                sb.append("\n");

                for (List<String> row : res.rows) {
                    sb.append("|");
                    for (String val : row) {
                        sb.append(" ").append(escapeTable(val)).append(" |");
                    }
                    sb.append("\n");
                }
            }
            if (res.rows.isEmpty()) {
                sb.append("(no rows)\n");
            }
        } else {
            sb.append("rows_affected: ").append(res.rowsAffected).append("\n");
        }

        sb.append("\n=== SQL END ===\n");
        return sb.toString();
    }

    private static String escapeTable(String val) {
        if (val == null) return "NULL";
        return val.replace("|", "\\|").replace("\n", " ").replace("\r", "");
    }

    private static String oneLine(String s, int max) {
        if (s == null) return "";
        String one = s.replaceAll("\\s+", " ").trim();
        return one.length() > max ? one.substring(0, max) + "…" : one;
    }

    private static String truncateForLog(String sql) {
        String one = sql == null ? "" : sql.replaceAll("\\s+", " ").trim();
        return one.length() > 160 ? one.substring(0, 160) + "…" : one;
    }
}