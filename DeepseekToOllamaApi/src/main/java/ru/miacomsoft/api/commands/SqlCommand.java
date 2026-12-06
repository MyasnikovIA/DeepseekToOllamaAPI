package ru.miacomsoft.api.commands;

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

/**
 * Экспандер "sql:<name> <SQL...>" — выполнить SQL-запрос и вложить его
 * результат в контекст чата для LLM.
 *
 * Работает в двух сценариях:
 *   1) Пользователь ввёл "sql:<name> <SELECT ...>" в чат — контекст-экспандер
 *      (invisibleToUser=true, как read:/readdir:). Запрос выполняется,
 *      структурированный блок "=== SQL START/END ===" попадает в историю LLM.
 *
 *   2) LLM в [FETCH] (Anthropic) или через native tool-call "query_database"
 *      (Hermes) вызывает "sql:<name> <SELECT ...>". FetchOrchestrator дергает
 *      CommandRouter.tryExpandContext(d.directive(), true, …), а тот вызывает
 *      markFromLlm() — поэтому readOnly = !AppConfig.allowLlmDbWrite.
 *
 * Формат ввода:
 *   sql:<name> SELECT * FROM users
 *   sql:<name>
 *   SELECT * FROM users
 *   WHERE id = 1
 *
 * где <name> — имя подключения из DbRegistry; после него — всё, что осталось,
 * считается SQL-текстом (включая переводы строк).
 *
 * Блок в контексте:
 *
 *   === SQL START ===
 *   connection: prod (postgresql)
 *   query: SELECT * FROM users LIMIT 10
 *   rows: 5
 *   elapsed_ms: 12
 *   --- columns ---
 *   id | name | email
 *   --- rows ---
 *   1 | Alice | a@x
 *   2 | Bob   | b@x
 *   === SQL END ===
 *
 * Для не-SELECT запросов:
 *   === SQL START ===
 *   connection: prod (postgresql)
 *   query: INSERT INTO users ...
 *   rows_affected: 1
 *   elapsed_ms: 8
 *   === SQL END ===
 */
public class SqlCommand implements ContextExpander {

    /**
     * Маркер «вызов идёт из LLM». Устанавливается/снимается CommandRouter
     * вокруг вызова expand() для FETCH-директив. Позволяет SqlCommand
     * не разрешать write-запросы LLM, если allow_llm_db_write=false.
     */
    private static final ThreadLocal<Boolean> FROM_LLM = new ThreadLocal<>();

    static void markFromLlm()      { FROM_LLM.set(Boolean.TRUE); }
    static void clearFromLlm()     { FROM_LLM.remove(); }
    static boolean isFromLlm()     { return Boolean.TRUE.equals(FROM_LLM.get()); }

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("sql")
                || lower.equals("sql:")
                || lower.startsWith("sql:");
    }

    @Override
    public boolean allowedForLlm() {
        // Разрешаем LLM вызывать sql: только если это включено в config.
        return AppConfig.current().allowLlmDb;
    }

    @Override
    public String expand(String input) throws IOException {
        if (input == null) throw new IOException("empty input");

        // Обрезаем префикс "sql:"
        String raw = input.substring(input.indexOf(':') + 1).trim();
        if (raw.isEmpty()) {
            throw new IOException("usage: `sql:<name> <SQL...>` — connection name followed "
                    + "by SQL (SELECT/INSERT/UPDATE/DELETE/CREATE/...). "
                    + "List available connections with `db: list`.");
        }

        // Имя подключения — первый whitespace-разделённый токен; остальное — SQL.
        int nameEnd = 0;
        while (nameEnd < raw.length() && !Character.isWhitespace(raw.charAt(nameEnd))) {
            nameEnd++;
        }
        String connName = raw.substring(0, nameEnd);
        String sql = nameEnd < raw.length() ? raw.substring(nameEnd).trim() : "";

        if (sql.isEmpty()) {
            throw new IOException("no SQL provided for connection `" + connName + "`. "
                    + "Usage: `sql:" + connName + " SELECT * FROM ...`");
        }

        DbConnectionInfo info = DbRegistry.get(connName);
        if (info == null) {
            String hint = DbRegistry.isEmpty()
                    ? " (no connections registered — use `db: add ...` or config.json)"
                    : " (known: " + String.join(", ", DbRegistry.list().stream()
                    .map(c -> c.name).toList()) + ")";
            throw new IOException("unknown connection `" + connName + "`" + hint);
        }

        // readOnly: только для вызовов из LLM, и только если запись не разрешена.
        boolean fromLlm = isFromLlm();
        boolean readOnly = fromLlm && !AppConfig.current().allowLlmDbWrite;

        Log.info(LogSubsystem.CMD, "sql[" + connName + "]: fromLlm=" + fromLlm
                + ", readOnly=" + readOnly + ", sql=" + truncateForLog(sql));

        try {
            DbQueryExecutor.Result res = DbQueryExecutor.execute(info, sql, readOnly);
            return buildBlock(info, sql, res);
        } catch (SQLException e) {
            String msg = "SQL error on `" + connName + "`: " + e.getMessage();
            Log.warn(LogSubsystem.CMD, msg);
            throw new IOException(msg);
        }
    }

    @Override
    public String getName() {
        return "sql:<name> <SQL>";
    }

    @Override
    public String getDescription() {
        return "Execute a SQL query against a named database connection. The result is "
                + "injected into the chat context as a structured `=== SQL START/END ===` "
                + "block. Connection name must match one registered via config.json "
                + "(`db_connections`) or command `db: add ...`. "
                + "Read-only for LLM unless `allow_llm_db_write=true`. "
                + "Write freely for user-initiated queries.";
    }

    // ============================================================
    //  Форматирование результата
    // ============================================================

    private String buildBlock(DbConnectionInfo info, String sql, DbQueryExecutor.Result res) {
        StringBuilder sb = new StringBuilder();
        sb.append("=== SQL START ===\n");
        sb.append("connection: ").append(info.name)
                .append(" (").append(info.effectiveType()).append(")\n");
        sb.append("query: ").append(oneLine(sql, 500)).append("\n");
        sb.append("elapsed_ms: ").append(res.elapsedMs).append("\n");

        if (res.select) {
            sb.append("rows: ").append(res.rows.size()).append("\n");
            if (res.truncated) {
                sb.append("truncated: true (limits: ")
                        .append(DbQueryExecutor.MAX_ROWS).append(" rows / ")
                        .append(DbQueryExecutor.MAX_CELL_CHARS).append(" chars/cell)\n");
            }
            sb.append("--- columns ---\n");
            sb.append(String.join(" | ", res.columns)).append("\n");
            sb.append("--- rows ---\n");
            for (List<String> row : res.rows) {
                sb.append(joinRow(row)).append("\n");
            }
            if (res.rows.isEmpty()) {
                sb.append("(no rows)\n");
            }
        } else {
            sb.append("rows_affected: ").append(res.rowsAffected).append("\n");
        }

        sb.append("=== SQL END ===\n");
        return sb.toString();
    }

    private static String joinRow(List<String> row) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < row.size(); i++) {
            if (i > 0) sb.append(" | ");
            String v = row.get(i);
            sb.append(v == null ? "NULL" : v.replace("\n", "\\n").replace("\r", ""));
        }
        return sb.toString();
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