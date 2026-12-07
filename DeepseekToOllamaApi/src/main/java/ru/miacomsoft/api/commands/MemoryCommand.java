package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.core.ApiEndpointInfo;
import ru.miacomsoft.api.core.ApiEndpointRegistry;
import ru.miacomsoft.api.core.FileRegistry;
import ru.miacomsoft.api.db.DbConnectionInfo;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.memory.MemoryEntry;
import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

public class MemoryCommand implements Command {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("memory")
                || lower.equals("memory:")
                || lower.startsWith("memory: ");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
        String args = input.length() > 7 ? input.substring(7).trim() : "";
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

            if (!MemoryService.enabled()) {
                sse.textDelta("❌ Long-term memory is disabled: "
                        + MemoryService.initError() + "\n"
                        + "(check `memory_db_path` in config.json and that sqlite-jdbc is on classpath)\n");
                sse.finish("end_turn");
                return;
            }

            if (args.isEmpty() || lowerArgs.equals("list")) {
                sse.textDelta(buildListText(null));
            } else if (lowerArgs.startsWith("list ")) {
                String cat = args.substring(5).trim();
                sse.textDelta(buildListText(cat));
            } else if (lowerArgs.equals("stats")) {
                sse.textDelta(buildStatsText());
            } else if (lowerArgs.equals("clear")) {
                int n = MemoryService.clear();
                sse.textDelta("✅ Cleared " + n + " entries from long-term memory.\n");
            } else if (lowerArgs.startsWith("show ")) {
                sse.textDelta(buildShowText(args.substring(5).trim()));
            } else if (lowerArgs.startsWith("forget ")) {
                sse.textDelta(buildForgetText(args.substring(7).trim()));
            } else if (lowerArgs.startsWith("search ")) {
                sse.textDelta(buildSearchText(args.substring(7).trim()));
            } else if (lowerArgs.startsWith("to-file ")) {
                sse.textDelta(buildToFileText(args.substring(8).trim()));
            } else if (lowerArgs.startsWith("remember ")) {
                sse.textDelta(buildRememberText(args.substring(9).trim()));
            } else {
                sse.textDelta("❌ Unknown subcommand.\n"
                        + "Try:\n"
                        + "- `memory: list [<category>]`\n"
                        + "- `memory: show <key>`\n"
                        + "- `memory: remember <key> = <value>`\n"
                        + "- `memory: remember <key> [<category>] = <value>`\n"
                        + "- `memory: forget <key>`\n"
                        + "- `memory: search <query>`\n"
                        + "- `memory: to-file <key>`\n"
                        + "- `memory: clear`\n"
                        + "- `memory: stats`\n");
            }

            sse.finish("end_turn");
        } catch (Exception e) {
            sse.fail("memory command failed: " + e.getMessage());
        }
    }

    @Override
    public String getName() {
        return "memory: <subcommand>";
    }

    @Override
    public String getDescription() {
        return "Manage long-term memory (SQLite + embeddings). "
                + "`memory: remember <key> = <value>` — запомнить. "
                + "Категории, при которых значение авто-регистрируется в реестрах:\n"
                + "  • `db_connection`   — `jdbc:<url> user=… password=… [type=…]`;\n"
                + "  • `api_endpoint`    — `url=<url> [api_key=<key>]` (для `model:use`);\n"
                + "  • `named_directory` — абсолютный путь к каталогу.\n"
                + "Прочее: `memory: list [<cat>]`, `memory: show <key>`, `memory: forget <key>`, "
                + "`memory: search <query>`, `memory: to-file <key>`, `memory: clear`, `memory: stats`.";
    }

    // ============================================================
    //  Подкоманды
    // ============================================================

    private String buildListText(String category) {
        List<MemoryEntry> entries = (category == null || category.isBlank())
                ? MemoryService.listAll()
                : MemoryService.listByCategory(category);

        if (entries.isEmpty()) {
            return "*(long-term memory is empty"
                    + (category != null ? " in category `" + category + "`" : "")
                    + ")*\n";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("**Memory entries:** ").append(entries.size())
                .append(category != null ? " (category `" + category + "`)" : "")
                .append("\n\n");
        sb.append("| key | category | updated | value |\n");
        sb.append("|---|---|---|---|\n");
        for (MemoryEntry e : entries) {
            String preview = e.value.length() > 60
                    ? e.value.substring(0, 60).replace("\n", " ") + "…"
                    : e.value.replace("\n", " ");
            sb.append("| `").append(e.key).append("` ")
                    .append("| ").append(e.category)
                    .append(" | ").append(java.time.Instant.ofEpochMilli(e.updatedAt))
                    .append(" | ").append(preview).append(" |\n");
        }
        sb.append("\nUse `memory: show <key>` for full value.\n");
        return sb.toString();
    }

    private String buildShowText(String key) {
        if (key.isEmpty()) return "❌ Usage: `memory: show <key>`\n";
        MemoryEntry e = MemoryService.recallByKey(key);
        if (e == null) return "❌ Not found: `" + key + "`\n";

        StringBuilder sb = new StringBuilder();
        sb.append("**Memory `").append(e.key).append("`**\n\n");
        sb.append("- category: `").append(e.category).append("`\n");
        sb.append("- created: ").append(java.time.Instant.ofEpochMilli(e.createdAt)).append("\n");
        sb.append("- updated: ").append(java.time.Instant.ofEpochMilli(e.updatedAt)).append("\n");
        sb.append("- embedding: ").append(e.embedding == null
                ? "*(none)*"
                : e.embedding.length + "d, model=`" + e.embeddingModel + "`").append("\n");
        if (e.metadata != null && !e.metadata.isBlank()) {
            sb.append("- metadata: `").append(e.metadata).append("`\n");
        }
        if ("db_connection".equalsIgnoreCase(e.category)) {
            DbConnectionInfo c = DbRegistry.get(e.key);
            sb.append("- db_registered: ")
                    .append(c == null
                            ? "❌ (no active DB connection — remove & re-remember to fix)"
                            : "✅ " + c.effectiveType())
                    .append("\n");
        } else if ("api_endpoint".equalsIgnoreCase(e.category)) {
            ApiEndpointInfo ep = ApiEndpointRegistry.get(e.key);
            sb.append("- api_registered: ")
                    .append(ep == null
                            ? "❌ (no active endpoint — remove & re-remember to fix)"
                            : "✅ url=" + ep.url + " api_key=" + ep.maskedApiKey())
                    .append("\n");
        }
        sb.append("\n```\n").append(e.value).append("\n```\n");
        return sb.toString();
    }

    private String buildForgetText(String key) {
        if (key.isEmpty()) return "❌ Usage: `memory: forget <key>`\n";
        boolean ok = MemoryService.forget(key);
        return ok ? "✅ Forgot `" + key + "`.\n" : "❌ Not found: `" + key + "`\n";
    }

    private String buildSearchText(String query) {
        if (query.isEmpty()) return "❌ Usage: `memory: search <query>`\n";
        List<MemoryEntry> hits = MemoryService.search(query);
        if (hits.isEmpty()) {
            return "*(no matching memory entries for: `" + query + "`)*\n";
        }
        return MemoryService.buildMemoryBlock(hits, "search:" + query);
    }

    private String buildRememberText(String rest) {
        int eq = rest.indexOf('=');
        if (eq < 0) {
            return "❌ Usage: `memory: remember <key> = <value>`\n"
                    + "   or: `memory: remember <key> [<category>] = <value>`\n";
        }
        String lhs = rest.substring(0, eq).trim();
        String value = rest.substring(eq + 1).trim();
        if (lhs.isEmpty() || value.isEmpty()) {
            return "❌ Both key and value are required.\n";
        }

        String key;
        String category;
        int sp = lhs.indexOf(' ');
        if (sp < 0) {
            key = lhs;
            category = "text";
        } else {
            key = lhs.substring(0, sp).trim();
            category = lhs.substring(sp + 1).trim();
            if (category.isEmpty()) category = "text";
        }

        MemoryService.Result r = MemoryService.remember(key, value, category, null);
        if (!r.ok) return "❌ " + r.message + "\n";

        StringBuilder sb = new StringBuilder();
        sb.append("✅ Remembered `").append(key).append("` (category=`")
                .append(category).append("`)");
        if (r.entry != null && r.entry.embedding != null) {
            sb.append(", embedding=").append(r.entry.embedding.length).append("d");
        } else {
            sb.append(" *(no embedding — search by text won't match this entry)*");
        }
        sb.append("\n");

        if ("db_connection".equalsIgnoreCase(category)) {
            DbConnectionInfo c = DbRegistry.get(key);
            if (c != null && r.dbRegistered) {
                sb.append("🔗 Auto-registered DB connection `").append(key)
                        .append("` (").append(c.effectiveType()).append(").\n");
            } else {
                sb.append("⚠️ Auto-registration failed — value must start with ")
                        .append("`jdbc:` (e.g. `jdbc:postgresql://host:5432/db user=x password=y`).\n");
            }
        } else if ("api_endpoint".equalsIgnoreCase(category)) {
            ApiEndpointInfo ep = ApiEndpointRegistry.get(key);
            if (ep != null && r.dbRegistered) {
                sb.append("🌐 Auto-registered API endpoint `").append(key).append("`\n")
                        .append("  url: `").append(ep.url).append("`\n")
                        .append("  api_key: `").append(ep.maskedApiKey()).append("`\n")
                        .append("Now available via `model:list`, `model:endpoints`, ")
                        .append("`model:use ").append(key).append(" <model>`.\n");
            } else {
                sb.append("⚠️ Auto-registration failed — value must contain ")
                        .append("`url=<url>` or start with `http(s)://` ")
                        .append("(optionally: `api_key=<key>`).\n");
            }
        }
        return sb.toString();
    }

    private String buildToFileText(String key) {
        if (key.isEmpty()) return "❌ Usage: `memory: to-file <key>`\n";
        MemoryEntry e = MemoryService.recallByKey(key);
        if (e == null) return "❌ Not found in memory: `" + key + "`\n";

        String fileName = "memory-" + sanitizeFileName(key) + ".txt";
        String header = "=== MEMORY-EXPORTED FILE ===\n"
                + "source: long-term-memory\n"
                + "original_key: " + e.key + "\n"
                + "category: " + e.category + "\n"
                + "created: " + java.time.Instant.ofEpochMilli(e.createdAt) + "\n"
                + "updated: " + java.time.Instant.ofEpochMilli(e.updatedAt) + "\n";
        if (e.metadata != null && !e.metadata.isBlank()) {
            header += "metadata: " + e.metadata + "\n";
        }
        header += "--- content ---\n";

        String content = header + e.value;
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        String base64 = Base64.getEncoder().encodeToString(bytes);

        long memSize = bytes.length + (long) base64.length() * 2;
        FileRegistry.FileData data = new FileRegistry.FileData(
                fileName, "text/plain", base64, memSize);

        String fileId = FileRegistry.generateId();
        boolean ok = FileRegistry.put(fileId, data);
        if (!ok) {
            long usedMb = FileRegistry.getTotalBytes() / 1024 / 1024;
            long limitMb = AppConfig.current().maxFileStorageBytes / 1024 / 1024;
            return "❌ File storage limit exceeded (" + usedMb + " MB / " + limitMb + " MB).\n"
                    + "Use `file: delete <id>` to free space.\n";
        }

        return "✅ Exported memory `" + e.key + "` to FileRegistry.\n"
                + "- file_id: `" + fileId + "`\n"
                + "- name: `" + fileName + "`\n"
                + "- size: " + bytes.length + " B\n";
    }

    private String buildStatsText() {
        int n = MemoryService.count();
        String model = MemoryService.getEmbeddingModel();
        AppConfig cfg = AppConfig.current();

        StringBuilder sb = new StringBuilder();
        sb.append("**Long-term memory stats**\n\n");
        sb.append("- entries: ").append(n).append("\n");
        sb.append("- embedding model: `").append(model == null ? "<not set>" : model).append("`\n");
        sb.append("- top_k: ").append(cfg.memoryTopK).append("\n");
        sb.append("- min_score: ").append(cfg.memoryMinScore).append("\n");
        sb.append("- db path: `").append(cfg.memoryDbPath).append("`\n");
        sb.append("- llm can read: ").append(cfg.allowLlmMemory).append("\n");
        sb.append("- llm can write: ").append(cfg.allowLlmMemoryWrite).append("\n");
        return sb.toString();
    }

    private static String sanitizeFileName(String key) {
        String s = key.replaceAll("[^a-zA-Z0-9._-]+", "_");
        return s.length() > 60 ? s.substring(0, 60) : s;
    }
}