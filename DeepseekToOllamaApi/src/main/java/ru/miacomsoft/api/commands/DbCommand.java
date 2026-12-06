package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.db.DbConnectionInfo;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * Команда "db:" — управление именованными подключениями к БД.
 *
 *   db:                       — синоним "db: list"
 *   db: list                  — таблица всех подключений
 *   db: test <name>           — проверить соединение (open+close)
 *   db: info <name>           — подробности одного подключения
 *   db: remove <name>         — удалить из in-memory реестра
 *                               (config.json при рестарте снова загрузит его)
 *   db: add <name> <type> <url> [user=xxx] [password=yyy]
 *                             — добавить подключение в runtime.
 *                               type: oracle | postgresql | sqlite | (пусто — авто).
 *
 * Примеры:
 *   db: add prod postgresql jdbc:postgresql://db.local:5432/app user=app password=secret
 *   db: add local sqlite jdbc:sqlite:/tmp/test.db
 *   db: test prod
 */
public class DbCommand implements Command {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("db")
                || lower.equals("db:")
                || lower.startsWith("db: ");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
        // Аргументы после "db:"
        String args = input.length() > 3 ? input.substring(3).trim() : "";
        String lowerArgs = args.toLowerCase(Locale.ROOT);

        String text;
        if (args.isEmpty() || lowerArgs.equals("list")) {
            text = buildListText();
        } else if (lowerArgs.startsWith("test ")) {
            text = runTest(args.substring(5).trim());
        } else if (lowerArgs.startsWith("info ")) {
            text = buildInfoText(args.substring(5).trim());
        } else if (lowerArgs.startsWith("remove ")) {
            text = runRemove(args.substring(7).trim());
        } else if (lowerArgs.startsWith("add ")) {
            text = runAdd(args.substring(4).trim());
        } else {
            text = "❌ Unknown subcommand.\n"
                    + "Try:\n"
                    + "- `db: list`\n"
                    + "- `db: test <name>`\n"
                    + "- `db: info <name>`\n"
                    + "- `db: remove <name>`\n"
                    + "- `db: add <name> <type> <url> [user=xxx] [password=yyy]`\n";
        }

        respondWithText(ex, text);
    }

    @Override
    public String getName() {
        return "db: <subcommand>";
    }

    @Override
    public String getDescription() {
        return "Manage named database connections used by `sql:<name> <query>` and by the LLM "
                + "via `[FETCH] sql:<name> <query>` / tool `query_database`. "
                + "Supports Oracle, PostgreSQL, SQLite (JDBC). Subcommands: list, test, info, "
                + "remove, add.";
    }

    // ============================================================
    //  Подкоманды
    // ============================================================

    private String buildListText() {
        List<DbConnectionInfo> all = DbRegistry.list();
        if (all.isEmpty()) {
            return "*(no database connections registered)*\n\n"
                    + "Add via config.json → \"db_connections\": [...] "
                    + "or command `db: add <name> <type> <url> [user=xxx] [password=yyy]`.\n";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("**Database connections:** ").append(all.size()).append("\n\n");
        sb.append("| name | type | url | user | password |\n");
        sb.append("|---|---|---|---|---|\n");
        for (DbConnectionInfo c : all) {
            sb.append("| `").append(c.name).append("` ")
                    .append("| ").append(c.effectiveType())
                    .append(" | `").append(escapeMd(c.url)).append("` ")
                    .append("| ").append(c.user.isEmpty() ? "—" : "`" + escapeMd(c.user) + "`")
                    .append(" | ").append(c.password.isEmpty() ? "—" : "*(set)*")
                    .append(" |\n");
        }
        sb.append("\nUse `db: info <name>`, `db: test <name>`, `db: remove <name>`.\n");
        sb.append("Query via `sql:<name> <SELECT ...>`.\n");
        return sb.toString();
    }

    private String buildInfoText(String name) {
        if (name.isEmpty()) return "❌ Usage: `db: info <name>`\n";
        DbConnectionInfo c = DbRegistry.get(name);
        if (c == null) return "❌ Connection not found: `" + name + "`\n";
        StringBuilder sb = new StringBuilder();
        sb.append("**Connection `").append(c.name).append("`**\n\n");
        sb.append("- type: `").append(c.effectiveType()).append("`\n");
        sb.append("- url: `").append(c.url).append("`\n");
        sb.append("- user: ").append(c.user.isEmpty() ? "*(none)*" : "`" + c.user + "`").append("\n");
        sb.append("- password: ").append(c.password.isEmpty() ? "*(none)*" : "*(set, hidden)*").append("\n");
        return sb.toString();
    }

    private String runTest(String name) {
        if (name.isEmpty()) return "❌ Usage: `db: test <name>`\n";
        DbConnectionInfo c = DbRegistry.get(name);
        if (c == null) return "❌ Connection not found: `" + name + "`\n";

        Properties props = new Properties();
        if (!c.user.isEmpty()) props.setProperty("user", c.user);
        if (!c.password.isEmpty()) props.setProperty("password", c.password);

        long t0 = System.currentTimeMillis();
        try (Connection conn = DriverManager.getConnection(c.url, props)) {
            long dt = System.currentTimeMillis() - t0;
            boolean valid = conn.isValid(5);
            Log.info(LogSubsystem.CMD, "db test OK: " + c.name + " (" + dt + " ms, valid=" + valid + ")");
            return "✅ Connection `" + c.name + "` OK (" + dt + " ms, valid=" + valid + ")\n";
        } catch (SQLException e) {
            Log.warn(LogSubsystem.CMD, "db test failed: " + c.name + ": " + e.getMessage());
            return "❌ Connection `" + c.name + "` FAILED: " + e.getMessage() + "\n";
        }
    }

    private String runRemove(String name) {
        if (name.isEmpty()) return "❌ Usage: `db: remove <name>`\n";
        DbConnectionInfo removed = DbRegistry.remove(name);
        if (removed == null) return "❌ Connection not found: `" + name + "`\n";
        return "✅ Connection `" + name + "` removed from in-memory registry.\n"
                + "(If it came from config.json, it will be re-added on next restart.)\n";
    }

    private String runAdd(String args) {
        // Формат: <name> <type> <url> [user=xxx] [password=yyy]
        if (args.isEmpty()) return "❌ Usage: `db: add <name> <type> <url> [user=xxx] [password=yyy]`\n";

        List<String> tokens = tokenize(args);
        if (tokens.size() < 3) {
            return "❌ Need at least `<name> <type> <url>`. "
                    + "Example: `db: add prod postgresql jdbc:postgresql://localhost:5432/app "
                    + "user=app password=secret`\n";
        }

        String name = tokens.get(0);
        String type = tokens.get(1);
        String url = tokens.get(2);
        String user = "";
        String password = "";

        for (int i = 3; i < tokens.size(); i++) {
            String t = tokens.get(i);
            int eq = t.indexOf('=');
            if (eq <= 0) continue;
            String k = t.substring(0, eq).toLowerCase(Locale.ROOT);
            String v = t.substring(eq + 1);
            if (k.equals("user")) user = v;
            else if (k.equals("password")) password = v;
        }

        DbConnectionInfo info = new DbConnectionInfo(name, type, url, user, password);
        if (!info.isValid()) {
            return "❌ Invalid connection info (name and url required).\n";
        }
        if (DbRegistry.get(name) != null) {
            return "❌ Connection with name `" + name + "` already exists. "
                    + "Use `db: remove " + name + "` first.\n";
        }
        DbRegistry.put(info);
        return "✅ Connection `" + name + "` added (" + info.effectiveType()
                + "). Test with `db: test " + name + "`.\n";
    }

    // ============================================================
    //  Helpers
    // ============================================================

    /**
     * Простая токенизация по пробелам с поддержкой двойных кавычек.
     * Пример: {@code add prod postgresql "jdbc:postgresql://a b:5432/app" user=x}
     * разбивается на: [add, prod, postgresql, jdbc:postgresql://a b:5432/app, user=x].
     */
    private static List<String> tokenize(String s) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') { inQuote = !inQuote; continue; }
            if (!inQuote && Character.isWhitespace(c)) {
                if (cur.length() > 0) { out.add(cur.toString()); cur.setLength(0); }
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private static String escapeMd(String s) {
        if (s == null) return "";
        return s.replace("`", "\\`").replace("|", "\\|");
    }

    private static void respondWithText(HttpExchange ex, String text) throws IOException {
        Http.setCors(ex);
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);

        OutputStream os = ex.getResponseBody();
        SseWriter sse = new SseWriter(os);
        try {
            sse.startMessage("system");
            sse.textDelta(text);
            sse.finish("end_turn");
        } catch (Exception e) {
            sse.fail("db command failed: " + e.getMessage());
        }
    }
}