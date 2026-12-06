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

public class DbCommand implements Command {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("db") || lower.startsWith("db:");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
        String args = input.length() > 3 ? input.substring(3).trim() : "";
        String lowerArgs = args.toLowerCase(Locale.ROOT);

        String text;
        if (args.isEmpty() || lowerArgs.equals("list")) text = buildListText();
        else if (lowerArgs.startsWith("test ")) text = runTest(args.substring(5).trim());
        else if (lowerArgs.startsWith("info ")) text = buildInfoText(args.substring(5).trim());
        else if (lowerArgs.startsWith("remove ")) text = runRemove(args.substring(7).trim());
        else if (lowerArgs.startsWith("add ")) text = runAdd(args.substring(4).trim());
        else if (lowerArgs.startsWith("to-memory ")) text = runToMemory(args.substring(10).trim());
        else text = "❌ Unknown subcommand.\nTry: `db: list`, `db: add ...`, `db: test ...`.\n";

        respondWithText(ex, text);
    }

    @Override
    public String getName() { return "db: <subcommand>"; }

    @Override
    public String getDescription() {
        return "Manage named database connections. Subcommands: list, test, info, remove, add, to-memory.";
    }

    private String buildListText() {
        List<DbConnectionInfo> all = DbRegistry.list();
        if (all.isEmpty()) return "*(no database connections registered)*\n";

        StringBuilder sb = new StringBuilder("**Database connections:** ").append(all.size()).append("\n\n");
        sb.append("| name | type | source | url | user | password |\n|---|---|---|---|---|---|\n");
        for (DbConnectionInfo c : all) {
            sb.append("| `").append(c.name).append("` | ").append(c.effectiveType())
                    .append(" | ").append(sourceLabel(c.source))
                    .append(" | `").append(escapeMd(c.url)).append("` | ")
                    .append(c.user.isEmpty() ? "—" : "`" + escapeMd(c.user) + "`").append(" | ")
                    .append(c.password.isEmpty() ? "—" : "*(set)*").append(" |\n");
        }
        return sb.toString();
    }

    private String buildInfoText(String name) {
        if (name.isEmpty()) return "❌ Usage: `db: info <name>`\n";
        DbConnectionInfo c = DbRegistry.get(name);
        if (c == null) return "❌ Connection not found: `" + name + "`\n";
        StringBuilder sb = new StringBuilder("**Connection `").append(c.name).append("`**\n\n");
        sb.append("- type: `").append(c.effectiveType()).append("`\n");
        sb.append("- source: ").append(sourceLabel(c.source)).append("\n");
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
            return "✅ Connection `" + c.name + "` OK (" + dt + " ms, valid=" + conn.isValid(5) + ")\n";
        } catch (SQLException e) {
            return "❌ Connection `" + c.name + "` FAILED: " + e.getMessage() + "\n";
        }
    }

    private String runRemove(String name) {
        if (name.isEmpty()) return "❌ Usage: `db: remove <name>`\n";
        DbConnectionInfo removed = DbRegistry.remove(name);
        if (removed == null) return "❌ Connection not found: `" + name + "`\n";
        return "✅ Connection `" + name + "` removed from in-memory registry.\n";
    }

    private String runAdd(String args) {
        if (args.isEmpty()) return "❌ Usage: `db: add <name> [<type>] <url> [user=xxx] [password=yyy]`\n";

        List<String> tokens = tokenize(args);
        if (tokens.size() < 2) return "❌ Need at least `<name> <url>` or `<name> <type> <url>`.\n";

        String name = tokens.get(0);
        String type = "";
        String url = "";
        int nextIdx = 1;

        // Умное определение: если второй токен содержит "://" или "jdbc:", то это URL, а type опущен
        if (tokens.size() > 1) {
            String token1 = tokens.get(1);
            if (token1.contains("://") || token1.toLowerCase(Locale.ROOT).startsWith("jdbc:")) {
                url = token1;
                nextIdx = 2;
            } else {
                type = token1;
                if (tokens.size() > 2) {
                    url = tokens.get(2);
                    nextIdx = 3;
                }
            }
        }

        if (url.isEmpty()) return "❌ URL is required.\n";

        String user = "";
        String password = "";
        for (int i = nextIdx; i < tokens.size(); i++) {
            String t = tokens.get(i);
            int eq = t.indexOf('=');
            if (eq <= 0) continue;
            String k = t.substring(0, eq).toLowerCase(Locale.ROOT);
            String v = t.substring(eq + 1);
            if (k.equals("user")) user = v;
            else if (k.equals("password")) password = v;
        }

        DbConnectionInfo info = new DbConnectionInfo(name, type, url, user, password, "memory");
        if (!info.isValid()) return "❌ Invalid connection info (name and url required).\n";
        if (DbRegistry.get(name) != null) return "❌ Connection with name `" + name + "` already exists.\n";

        if (MemoryService.enabled()) {
            StringBuilder val = new StringBuilder(info.url);
            if (!info.user.isEmpty()) val.append(" user=").append(info.user);
            if (!info.password.isEmpty()) val.append(" password=").append(info.password);
            if (!info.type.isEmpty()) val.append(" type=").append(info.type);

            MemoryService.Result r = MemoryService.remember(name, val.toString(), "db_connection", null);
            if (!r.ok) return "❌ Failed to store in memory: " + r.message + "\n";

            return "✅ Connection `" + name + "` added (" + info.effectiveType() + ").\n"
                    + "📦 Saved to long-term memory — it will survive proxy restarts.\n"
                    + "Test with `db: test " + name + "`.\n";
        } else {
            DbRegistry.put(new DbConnectionInfo(name, type, url, user, password, "runtime"));
            return "✅ Connection `" + name + "` added (session only, memory disabled).\n";
        }
    }

    private String runToMemory(String args) {
        if (args.isEmpty()) return "❌ Usage: `db: to-memory <name>`\n";
        String name = tokenize(args).get(0);
        if (!MemoryService.enabled()) return "❌ Long-term memory is disabled.\n";
        DbConnectionInfo c = DbRegistry.get(name);
        if (c == null) return "❌ Connection not found: `" + name + "`\n";

        StringBuilder val = new StringBuilder(c.url);
        if (!c.user.isEmpty()) val.append(" user=").append(c.user);
        if (!c.password.isEmpty()) val.append(" password=").append(c.password);
        if (!c.type.isEmpty()) val.append(" type=").append(c.type);

        MemoryService.Result r = MemoryService.remember(c.name, val.toString(), "db_connection", null);
        if (!r.ok) return "❌ Failed to store in memory: " + r.message + "\n";

        return "✅ Connection `" + c.name + "` saved to long-term memory.\n";
    }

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
            } else cur.append(c);
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    private static String escapeMd(String s) {
        return s == null ? "" : s.replace("`", "\\`").replace("|", "\\|");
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