package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.db.DbConnectionInfo;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.memory.MemoryService;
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
 *   db: list                  — таблица всех подключений (с колонкой source)
 *   db: test <name>           — проверить соединение (open+close)
 *   db: info <name>           — подробности одного подключения
 *   db: remove <name>         — удалить из in-memory реестра
 *                               (config.json / долговременная память при
 *                                рестарте снова загрузят его)
 *   db: add <name> <type> <url> [user=xxx] [password=yyy]
 *                             — добавить подключение в runtime (source=runtime;
 *                               НЕ переживает рестарт — используйте db: to-memory)
 *   db: to-memory <name> [category]
 *                             — выгрузить подключение в долговременную память
 *                               (по умолчанию category="db_connection").
 *                               После рестарта восстановится автоматически
 *                               (см. MemoryService.rehydrateDbConnections).
 *
 * Примеры:
 *   db: add prod postgresql jdbc:postgresql://db.local:5432/app user=app password=secret
 *   db: to-memory prod
 *   db: add local sqlite jdbc:sqlite:/tmp/test.db
 *   db: test prod
 *
 * Источники (в порядке приоритета при совпадении имён):
 *   runtime > memory > config
 * (записи из памяти «перекрывают» одноимённые config-записи на старте;
 *  см. Main → MemoryService.rehydrateDbConnections).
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
        } else if (lowerArgs.startsWith("to-memory ")) {
            text = runToMemory(args.substring(10).trim());
        } else {
            text = "❌ Unknown subcommand.\n"
                    + "Try:\n"
                    + "- `db: list`\n"
                    + "- `db: test <name>`\n"
                    + "- `db: info <name>`\n"
                    + "- `db: remove <name>`\n"
                    + "- `db: add <name> <type> <url> [user=xxx] [password=yyy]`\n"
                    + "- `db: to-memory <name> [category]`  ← постоянное хранение\n";
        }

        respondWithText(ex, text);
    }

    @Override
    public String getName() {
        return "db: <subcommand>";
    }

    @Override
    public String getDescription() {
        return "Manage named database connections. Sources: config.json → \"db_connections\", "
                + "long-term memory (category=db_connection, survives restarts), and runtime "
                + "(db: add — session only). Subcommands: list, test, info, remove, add, to-memory.";
    }

    // ============================================================
    //  Подкоманды
    // ============================================================

    private String buildListText() {
        List<DbConnectionInfo> all = DbRegistry.list();
        if (all.isEmpty()) {
            return "*(no database connections registered)*\n\n"
                    + "Add via config.json → \"db_connections\": [...] "
                    + "or command `db: add <name> <type> <url> [user=xxx] [password=yyy]`.\n"
                    + "For persistent storage use `memory: remember <name> db_connection = jdbc:...`.\n";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("**Database connections:** ").append(all.size()).append("\n\n");
        sb.append("| name | type | source | url | user | password |\n");
        sb.append("|---|---|---|---|---|---|\n");
        for (DbConnectionInfo c : all) {
            sb.append("| `").append(c.name).append("` ")
                    .append("| ").append(c.effectiveType())
                    .append(" | ").append(sourceLabel(c.source))
                    .append(" | `").append(escapeMd(c.url)).append("` ")
                    .append("| ").append(c.user.isEmpty() ? "—" : "`" + escapeMd(c.user) + "`")
                    .append(" | ").append(c.password.isEmpty() ? "—" : "*(set)*")
                    .append(" |\n");
        }
        sb.append("\nUse `db: info <name>`, `db: test <name>`, `db: remove <name>`.\n");
        sb.append("Query via `sql:<name> <SELECT ...>`.\n");
        sb.append("Persist runtime connection: `db: to-memory <name>`.\n");
        return sb.toString();
    }

    private String buildInfoText(String name) {
        if (name.isEmpty()) return "❌ Usage: `db: info <name>`\n";
        DbConnectionInfo c = DbRegistry.get(name);
        if (c == null) return "❌ Connection not found: `" + name + "`\n";
        StringBuilder sb = new StringBuilder();
        sb.append("**Connection `").append(c.name).append("`**\n\n");
        sb.append("- type: `").append(c.effectiveType()).append("`\n");
        sb.append("- source: ").append(sourceLabel(c.source)).append("\n");
        sb.append("- url: `").append(c.url).append("`\n");
        sb.append("- user: ").append(c.user.isEmpty() ? "*(none)*" : "`" + c.user + "`").append("\n");
        sb.append("- password: ").append(c.password.isEmpty() ? "*(none)*" : "*(set, hidden)*").append("\n");
        if ("runtime".equals(c.source)) {
            sb.append("\n⚠️ This connection is **runtime-only** and will be lost on restart.\n")
                    .append("Persist with `db: to-memory ").append(c.name).append("`.\n");
        } else if ("config".equals(c.source)) {
            sb.append("\nℹ️ From config.json. To override from memory: ")
                    .append("`memory: remember ").append(c.name)
                    .append(" db_connection = jdbc:...`.\n");
        } else if ("memory".equals(c.source)) {
            sb.append("\nℹ️ Restored from long-term memory (category=db_connection). ")
                    .append("Manage with `memory: show ").append(c.name)
                    .append("` / `memory: forget ").append(c.name).append("`.\n");
        }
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
        StringBuilder sb = new StringBuilder();
        sb.append("✅ Connection `").append(name).append("` removed from in-memory registry.\n");
        if ("config".equals(removed.source)) {
            sb.append("(It came from config.json — it will reappear on next restart.)\n");
        } else if ("memory".equals(removed.source)) {
            sb.append("(It was restored from long-term memory — use `memory: forget ")
                    .append(name).append("` to remove it permanently.)\n");
        }
        return sb.toString();
    }

    private String runAdd(String args) {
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

        DbConnectionInfo info = new DbConnectionInfo(name, type, url, user, password, "runtime");
        if (!info.isValid()) {
            return "❌ Invalid connection info (name and url required).\n";
        }
        if (DbRegistry.get(name) != null) {
            return "❌ Connection with name `" + name + "` already exists. "
                    + "Use `db: remove " + name + "` first.\n";
        }
        DbRegistry.put(info);
        return "✅ Connection `" + name + "` added (" + info.effectiveType()
                + ", source=runtime).\n"
                + "⚠️ Runtime-only — will be lost on restart. "
                + "Persist with `db: to-memory " + name + "`.\n"
                + "Test with `db: test " + name + "`.\n";
    }

    /**
     * Сохранить подключение в долговременную память (category="db_connection"),
     * чтобы оно восстановилось при следующем старте прокси.
     *
     * Формат:  to-memory <name> [<category>]
     */
    private String runToMemory(String args) {
        if (args.isEmpty()) return "❌ Usage: `db: to-memory <name> [category]`\n";
        List<String> tokens = tokenize(args);
        String name = tokens.get(0);
        String category = tokens.size() > 1 ? tokens.get(1) : "db_connection";
        if (!"db_connection".equalsIgnoreCase(category)) {
            return "❌ Only category `db_connection` is supported for `db: to-memory`.\n";
        }
        if (!MemoryService.enabled()) {
            return "❌ Long-term memory is disabled: " + MemoryService.initError() + "\n";
        }
        DbConnectionInfo c = DbRegistry.get(name);
        if (c == null) return "❌ Connection not found: `" + name + "`\n";

        // Собираем value в формате, который понимает autoRegisterDbConnection:
        //   jdbc:<url> [user=...] [password=...] [type=...]
        StringBuilder value = new StringBuilder();
        value.append(c.url);
        if (!c.user.isEmpty()) value.append(" user=").append(c.user);
        if (!c.password.isEmpty()) value.append(" password=").append(c.password);
        if (!c.type.isEmpty()) value.append(" type=").append(c.type);

        MemoryService.Result r = MemoryService.remember(
                c.name, value.toString(), "db_connection", null);
        if (!r.ok) return "❌ Failed to store in memory: " + r.message + "\n";

        Log.info(LogSubsystem.CMD, "db: to-memory OK: name='" + c.name
                + "' previous_source=" + c.source);
        return "✅ Connection `" + c.name + "` saved to long-term memory (category=db_connection).\n"
                + "It will be restored on next start (source=memory), overriding any "
                + "same-named entry from config.json.\n"
                + "Manage: `memory: show " + c.name + "` / `memory: forget " + c.name + "`.\n";
    }

    // ============================================================
    //  Helpers
    // ============================================================

    private static String sourceLabel(String src) {
        if (src == null || src.isBlank()) return "?";
        return switch (src.toLowerCase(Locale.ROOT)) {
            case "config"  -> "`config`";
            case "memory"  -> "`memory` *(persistent)*";
            case "runtime" -> "`runtime` *(session)*";
            default        -> "`" + src + "`";
        };
    }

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