package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.core.DirectoryInfo;
import ru.miacomsoft.api.core.DirectoryRegistry;
import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Команда "dir:" — управление именованными каталогами.
 *
 *   dir:                       — список всех каталогов
 *   dir: add <name> <path>     — добавить каталог в runtime (только на сессию)
 *   dir: remove <name>         — удалить каталог
 *   dir: to-memory <name>      — сохранить каталог в долговременную память
 *   dir: test <name>           — проверить, существует ли каталог и доступен ли он
 */
public class DirCommand implements Command {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("dir") || lower.startsWith("dir:");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
        String args = input.length() > 3 ? input.substring(3).trim() : "";
        String lowerArgs = args.toLowerCase(Locale.ROOT);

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

            String text;
            if (args.isEmpty() || lowerArgs.equals("list")) {
                text = buildListText();
            } else if (lowerArgs.startsWith("add ")) {
                text = runAdd(args.substring(4).trim());
            } else if (lowerArgs.startsWith("remove ")) {
                text = runRemove(args.substring(7).trim());
            } else if (lowerArgs.startsWith("to-memory ")) {
                text = runToMemory(args.substring(10).trim());
            } else if (lowerArgs.startsWith("test ")) {
                text = runTest(args.substring(5).trim());
            } else {
                text = "❌ Unknown subcommand. Try:\n"
                        + "- `dir: list`\n"
                        + "- `dir: add <name> <path>`\n"
                        + "- `dir: remove <name>`\n"
                        + "- `dir: to-memory <name>`\n"
                        + "- `dir: test <name>`\n";
            }

            sse.textDelta(text);
            sse.finish("end_turn");
        } catch (Exception e) {
            sse.fail("dir command failed: " + e.getMessage());
        }
    }

    @Override
    public String getName() {
        return "dir: <subcommand>";
    }

    @Override
    public String getDescription() {
        return "Manage named directories. `dir: list`, `dir: add <name> <path>`, `dir: remove <name>`, "
                + "`dir: to-memory <name>`, `dir: test <name>`. Named directories can be used in paths like `@web/index.html`.";
    }

    private String buildListText() {
        List<DirectoryInfo> all = DirectoryRegistry.list();
        if (all.isEmpty()) {
            return "*(no named directories registered)*\n\n"
                    + "Add via config.json → \"named_directories\": [...] or `dir: add <name> <path>`.\n";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("**Named directories:** ").append(all.size()).append("\n\n");
        sb.append("| name | path | source |\n|---|---|---|\n");
        for (DirectoryInfo c : all) {
            sb.append("| `@").append(c.name).append("/` ")
                    .append("| `").append(c.path).append("` ")
                    .append("| ").append(sourceLabel(c.source)).append(" |\n");
        }
        return sb.toString();
    }

    private String runAdd(String args) {
        if (args.isEmpty()) return "❌ Usage: `dir: add <name> <path>`\n";

        List<String> tokens = tokenize(args);
        if (tokens.size() < 2) return "❌ Usage: `dir: add <name> <path>`\n";

        String name = tokens.get(0);
        String pathStr = tokens.get(1);

        Path path = Paths.get(pathStr).toAbsolutePath().normalize();
        if (!Files.exists(path)) {
            try {
                Files.createDirectories(path);
            } catch (IOException e) {
                return "❌ Failed to create directory `" + path + "`: " + e.getMessage() + "\n";
            }
        }

        if (DirectoryRegistry.get(name) != null) {
            return "❌ Directory with name `@" + name + "/` already exists.\n";
        }

        DirectoryInfo info = new DirectoryInfo(name, path.toString(), "runtime");
        DirectoryRegistry.put(info);
        return "✅ Named directory `@" + name + "/` added → `" + path + "` *(runtime only, use `dir: to-memory " + name + "` to persist)*\n";
    }

    private String runRemove(String name) {
        if (name.isEmpty()) return "❌ Usage: `dir: remove <name>`\n";
        DirectoryInfo removed = DirectoryRegistry.remove(name);
        if (removed == null) return "❌ Named directory `@" + name + "/` not found.\n";
        return "✅ Named directory `@" + name + "/` removed from in-memory registry.\n";
    }

    private String runToMemory(String name) {
        if (name.isEmpty()) return "❌ Usage: `dir: to-memory <name>`\n";
        if (!MemoryService.enabled()) return "❌ Long-term memory is disabled.\n";

        DirectoryInfo c = DirectoryRegistry.get(name);
        if (c == null) return "❌ Named directory `@" + name + "/` not found.\n";

        MemoryService.Result r = MemoryService.remember(c.name, c.path, "named_directory", null);
        if (!r.ok) return "❌ Failed to store in memory: " + r.message + "\n";

        return "✅ Named directory `@" + c.name + "/` saved to long-term memory.\n"
                + "It will be restored on next start.\n"
                + "Manage: `memory: show " + c.name + "` / `memory: forget " + c.name + "`.\n";
    }

    private String runTest(String name) {
        if (name.isEmpty()) return "❌ Usage: `dir: test <name>`\n";
        DirectoryInfo c = DirectoryRegistry.get(name);
        if (c == null) return "❌ Named directory `@" + name + "/` not found.\n";

        Path p = Paths.get(c.path);
        if (!Files.exists(p)) return "❌ Directory `" + c.path + "` does NOT exist.\n";
        if (!Files.isDirectory(p)) return "❌ Path `" + c.path + "` exists but is NOT a directory.\n";
        if (!Files.isWritable(p)) return "⚠️ Directory `" + c.path + "` is NOT writable.\n";
        return "✅ Directory `" + c.path + "` exists and is writable.\n";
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
}