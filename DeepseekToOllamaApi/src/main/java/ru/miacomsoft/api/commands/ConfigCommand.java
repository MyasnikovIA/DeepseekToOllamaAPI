package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import ru.miacomsoft.api.core.ApiEndpointInfo;
import ru.miacomsoft.api.core.ApiEndpointRegistry;
import ru.miacomsoft.api.core.DirectoryInfo;
import ru.miacomsoft.api.core.DirectoryRegistry;
import ru.miacomsoft.api.core.OllamaClient;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public class ConfigCommand implements Command {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("config") || lower.startsWith("config:");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
        String args = input.length() > 7 ? input.substring(7).trim() : "";
        String lowerArgs = args.toLowerCase(Locale.ROOT);

        String text;
        if (args.isEmpty() || lowerArgs.equals("show")) {
            text = buildShowText();
        } else if (lowerArgs.equals("check")) {
            text = buildCheckText();
        } else if (lowerArgs.equals("path")) {
            text = buildPathText();
        } else if (lowerArgs.equals("reload")) {
            text = buildReloadText();
        } else {
            text = "❌ Unknown subcommand: `" + args + "`.\n";
        }

        respondWithText(ex, text);
    }

    @Override
    public String getName() { return "config: <show|check|path|reload>"; }

    @Override
    public String getDescription() {
        return "Inspect or reload the active configuration (config.json). "
                + "`config:show` also lists saved API endpoints.";
    }

    private String buildShowText() {
        AppConfig cfg = AppConfig.current();
        StringBuilder sb = new StringBuilder();
        sb.append("**Effective configuration**\n\n");
        sb.append("_Source:_ `").append(cfg.sourcePath == null ? "<defaults>" : cfg.sourcePath).append("`\n\n");

        sb.append("### Server\n");
        sb.append("- port: `").append(cfg.port).append("`\n");
        sb.append("- ollama_url: `").append(cfg.ollamaUrl).append("`\n");
        sb.append("- model: `").append(cfg.model).append("`\n");
        sb.append("- think: `").append(cfg.think).append("`\n");
        sb.append("- workspace_dir: `").append(RuntimeState.getWorkspaceDir()).append("`")
                .append(RuntimeState.getWorkspaceDir().equals(cfg.workspaceDir)
                        ? "" : " *(runtime override)*").append("\n");
        sb.append("- active endpoint: `").append(RuntimeState.getActiveEndpointName()).append("`\n");
        sb.append("- active endpoint URL: `").append(RuntimeState.getActiveEndpointUrl()).append("`\n");
        sb.append("- active model: `").append(RuntimeState.getActiveModel()).append("`\n");

        sb.append("\n### Auth\n");
        sb.append("- api_keys: ").append(cfg.apiKeys.isEmpty()
                ? "`<empty>`" : "`" + cfg.apiKeys.size() + "`").append("\n");

        sb.append("\n### LLM permissions\n");
        sb.append("- allow_llm_fetch: `").append(cfg.allowLlmFetch).append("`\n");
        sb.append("- allow_llm_exec: `").append(cfg.allowLlmExec).append("`\n");
        sb.append("- allow_llm_write: `").append(cfg.allowLlmWrite).append("`\n");
        sb.append("- allow_llm_db: `").append(cfg.allowLlmDb).append("`\n");
        sb.append("- allow_llm_db_write: `").append(cfg.allowLlmDbWrite).append("`\n");
        sb.append("- allow_llm_memory: `").append(cfg.allowLlmMemory).append("`\n");
        sb.append("- allow_llm_memory_write: `").append(cfg.allowLlmMemoryWrite).append("`\n");

        sb.append("\n### Directories\n");
        sb.append("- workspace_dir (config): `").append(cfg.workspaceDir).append("`\n");
        List<DirectoryInfo> dirs = DirectoryRegistry.list();
        if (dirs.isEmpty()) {
            sb.append("- named_directories: `<none>`\n");
        } else {
            sb.append("- named_directories: `").append(dirs.size()).append("`\n");
            for (DirectoryInfo d : dirs) {
                sb.append("  - `@").append(d.name).append("/` → `").append(d.path)
                        .append("` (").append(d.source).append(")\n");
            }
        }

        sb.append("\n### Database\n");
        sb.append("- db_connections: `").append(DbRegistry.size()).append("`\n");

        sb.append("\n### API Endpoints\n");
        List<ApiEndpointInfo> eps = ApiEndpointRegistry.list();
        sb.append("- api_endpoints: `").append(eps.size()).append("`\n");
        if (eps.isEmpty()) {
            sb.append("  *(empty — only active `cfg.ollama_url` is used as 'local')*\n");
        } else {
            for (ApiEndpointInfo ep : eps) {
                sb.append("  - `").append(ep.name).append("` → `").append(ep.url)
                        .append("` (").append(ep.source)
                        .append(", key=").append(ep.maskedApiKey()).append(")\n");
            }
        }
        sb.append("- active endpoint: `").append(RuntimeState.getActiveEndpointName())
                .append("` → `").append(RuntimeState.getActiveEndpointUrl()).append("`\n");

        sb.append("\n### Long-term memory\n");
        sb.append("- embedding_model: `").append(cfg.embeddingModel).append("`\n");
        sb.append("- memory_db_path: `").append(cfg.memoryDbPath).append("`\n");
        sb.append("- memory_top_k: `").append(cfg.memoryTopK).append("`\n");
        sb.append("- memory_min_score: `").append(cfg.memoryMinScore).append("`\n");
        sb.append("- status: ").append(MemoryService.enabled() ? "✅ enabled" : "❌ disabled").append("\n");

        return sb.toString();
    }

    private String buildCheckText() {
        AppConfig cfg = AppConfig.current();
        List<String> ok = new ArrayList<>();
        List<String> warn = new ArrayList<>();
        List<String> err = new ArrayList<>();

        // Workspace
        try {
            Path ws = Paths.get(RuntimeState.getWorkspaceDir()).toAbsolutePath();
            if (!Files.exists(ws)) {
                warn.add("workspace_dir does not exist yet: " + ws + " (will be created on first write)");
            } else if (!Files.isDirectory(ws)) {
                err.add("workspace_dir is not a directory: " + ws);
            } else if (!Files.isWritable(ws)) {
                err.add("workspace_dir is not writable: " + ws);
            } else {
                ok.add("workspace_dir `" + ws + "` accessible");
            }
        } catch (Exception e) {
            err.add("workspace_dir invalid: " + e.getMessage());
        }

        // Named directories
        for (DirectoryInfo d : DirectoryRegistry.list()) {
            try {
                Path p = Paths.get(d.path);
                if (!Files.exists(p)) {
                    warn.add("named dir `@" + d.name + "/` path does not exist: " + d.path);
                } else if (!Files.isWritable(p)) {
                    err.add("named dir `@" + d.name + "/` is not writable: " + d.path);
                } else {
                    ok.add("named dir `@" + d.name + "/` accessible");
                }
            } catch (Exception e) {
                err.add("named dir `@" + d.name + "/` invalid: " + e.getMessage());
            }
        }

        // API endpoints reachability
        for (ApiEndpointInfo ep : ApiEndpointRegistry.list()) {
            try {
                var tags = OllamaClient.tags(ep);
                var models = tags.optJSONArray("models");
                int count = models == null ? 0 : models.length();
                ok.add("endpoint `" + ep.name + "` reachable (" + count + " model(s), "
                        + ep.url + ")");
            } catch (Exception e) {
                String msg = e.getMessage();
                if (msg != null && msg.length() > 120) msg = msg.substring(0, 120) + "…";
                err.add("endpoint `" + ep.name + "` unreachable (" + ep.url + "): " + msg);
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("**Config check**\n\n");
        if (err.isEmpty() && warn.isEmpty()) sb.append("✅ All checks passed.\n");
        else sb.append("Errors: ").append(err.size())
                .append(", warnings: ").append(warn.size())
                .append(", ok: ").append(ok.size()).append("\n");

        if (!err.isEmpty()) {
            sb.append("\n### ❌ Errors\n");
            for (String e : err) sb.append("- ").append(e).append("\n");
        }
        if (!warn.isEmpty()) {
            sb.append("\n### ⚠️ Warnings\n");
            for (String w : warn) sb.append("- ").append(w).append("\n");
        }
        if (!ok.isEmpty()) {
            sb.append("\n### ✅ OK\n");
            for (String s : ok) sb.append("- ").append(s).append("\n");
        }
        return sb.toString();
    }

    private String buildPathText() {
        AppConfig cfg = AppConfig.current();
        return "**Config source:** `" + (cfg.sourcePath == null ? "<defaults>" : cfg.sourcePath) + "`\n";
    }

    private String buildReloadText() {
        return "⚠️ Reload not fully implemented for directories/endpoints in this version.\n"
                + "Please restart the proxy to apply changes to config.json.\n"
                + "(Runtime endpoints added with `model:add` are persisted in long-term memory "
                + "and are restored automatically on next start.)\n";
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
            sse.fail("config command failed: " + e.getMessage());
        }
    }
}