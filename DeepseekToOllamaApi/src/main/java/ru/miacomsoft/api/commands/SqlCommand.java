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
 * Если подключение <name> не зарегистрировано — вместо короткой ошибки
 * возвращается готовый рецепт: как создать подключение через db:add,
 * memory:remember или config.json, с подставленным <name>.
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
        return AppConfig.current().allowLlmDb;
    }

    @Override
    public String expand(String input) throws IOException {
        if (input == null) throw new IOException("empty input");

        String raw = input.substring(input.indexOf(':') + 1).trim();
        if (raw.isEmpty()) {
            throw new IOException("usage: `sql:<name> <SQL...>` — connection name followed "
                    + "by SQL (SELECT/INSERT/UPDATE/DELETE/CREATE/...). "
                    + "List available connections with `db: list`.");
        }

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
            throw new IOException(unknownConnectionHint(connName, sql));
        }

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
                + "(`db_connections`), long-term memory (category=db_connection), "
                + "or command `db: add ...`. Read-only for LLM unless `allow_llm_db_write=true`. "
                + "Write freely for user-initiated queries.";
    }

    // ============================================================
    //  Понятная подсказка при неизвестном подключении
    // ============================================================

    /**
     * Возвращает многострочный текст, который увидит пользователь, если
     * подключение <name> не найдено. Содержит:
     *   - факт отсутствия;
     *   - список уже известных подключений (если есть);
     *   - готовые команды для создания (db:add / memory:remember / config.json);
     *   - исходный запрос — чтобы после настройки его можно было повторить.
     *
     * Пример готового шаблона:
     *   db: add test postgresql jdbc:postgresql://HOST:5432/DBNAME user=USER password=PASSWORD
     */
    private static String unknownConnectionHint(String connName, String sql) {
        StringBuilder sb = new StringBuilder();
        sb.append("❌ Connection `").append(connName).append("` not found.\n");

        List<DbConnectionInfo> known = DbRegistry.list();
        if (known.isEmpty()) {
            sb.append("No database connections are registered.\n");
        } else {
            sb.append("Known connections: ");
            for (int i = 0; i < known.size(); i++) {
                if (i > 0) sb.append(", ");
                DbConnectionInfo c = known.get(i);
                sb.append(c.name).append(" (").append(c.source == null || c.source.isBlank()
                        ? "?" : c.source).append(")");
            }
            sb.append("\n");
        }

        sb.append("\n**How to create it** (pick one):\n");
        sb.append("\n1) Session-only (gone after restart):\n");
        sb.append("   `db: add ").append(connName)
                .append(" postgresql jdbc:postgresql://HOST:5432/DBNAME user=USER password=PASSWORD`\n");
        sb.append("   _(replace postgresql/jdbc:postgresql://… with your driver and JDBC URL — ")
                .append("oracle, sqlite, or `\"\"` to auto-detect)._ \n");

        sb.append("\n2) Persistent (survives restarts — recommended):\n");
        sb.append("   `memory: remember ").append(connName)
                .append(" db_connection = jdbc:postgresql://HOST:5432/DBNAME user=USER password=PASSWORD`\n");
        sb.append("   _(stored in SQLite memory; auto-registered in DbRegistry on each start)._ \n");

        sb.append("\n3) In config.json, under `\"db_connections\"`:\n");
        sb.append("   ```jsonc\n");
        sb.append("   { \"name\": \"").append(connName).append("\",\n");
        sb.append("     \"type\": \"postgresql\",\n");
        sb.append("     \"url\": \"jdbc:postgresql://HOST:5432/DBNAME\",\n");
        sb.append("     \"user\": \"USER\",\n");
        sb.append("     \"password\": \"PASSWORD\" }\n");
        sb.append("   ```\n");
        sb.append("   Apply without restart: `config: reload`.\n");

        sb.append("\n**After registration**, verify with:\n");
        sb.append("   `db: test ").append(connName).append("`\n");
        sb.append("   `db: list`\n");
        sb.append("   `db: info ").append(connName).append("`\n");

        sb.append("\nThen re-run the original query:\n");
        sb.append("   `sql: ").append(connName).append(" ")
                .append(oneLine(sql, 200)).append("`\n");

        return sb.toString();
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