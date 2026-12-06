package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.core.OllamaClient;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.db.DbConnectionInfo;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.AppConfig;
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
import java.util.Set;

/**
 * Команда "config:" — диагностика и перечитывание config.json.
 *
 *   config:               — синоним "config: show"
 *   config: show          — текущие применённые значения AppConfig
 *                           (помечены как явные / по умолчанию / авто)
 *   config: check         — валидация + предупреждения (диапазоны, опасные
 *                           флаги, доступность Ollama, memory_db_path)
 *   config: path          — абсолютный путь к загруженному config.json
 *   config: reload        — перечитать с диска и применить то, что можно
 *                           без рестарта; остальное — пометить как
 *                           "требует рестарта"
 *
 * Полезно, когда пользователь правит config.json и хочет убедиться,
 * что прокси применил именно то, что он написал.
 */
public class ConfigCommand implements Command {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("config")
                || lower.equals("config:")
                || lower.startsWith("config:");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
        // input гарантированно начинается с "config" (matches()).
        // Длина префикса "config:" == 7; оба варианта (с/без пробела) обрабатываются.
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
            text = "❌ Unknown subcommand: `" + args + "`.\n"
                    + "Try:\n"
                    + "- `config: show`   — текущие применённые значения\n"
                    + "- `config: check`  — валидация и предупреждения\n"
                    + "- `config: path`   — путь к загруженному config.json\n"
                    + "- `config: reload` — перечитать с диска\n";
        }

        respondWithText(ex, text);
    }

    @Override
    public String getName() {
        return "config: <show|check|path|reload>";
    }

    @Override
    public String getDescription() {
        return "Inspect or reload the active configuration (config.json). "
                + "`config: show` prints the current effective values with "
                + "explicit/default/auto markers; `config: check` validates ranges and "
                + "safety of dangerous flags; `config: path` prints the loaded file path; "
                + "`config: reload` re-reads config.json and applies runtime-safe fields.";
    }

    // ============================================================
    //  config: show
    // ============================================================

    private String buildShowText() {
        AppConfig cfg = AppConfig.current();
        StringBuilder sb = new StringBuilder();
        sb.append("**Effective configuration**\n\n");
        sb.append("_Source:_ `")
                .append(cfg.sourcePath == null ? "<defaults>" : cfg.sourcePath)
                .append("`\n\n");

        sb.append("### Server\n");
        sb.append("- port: `").append(cfg.port).append("`")
                .append(mark(cfg.port, AppConfig.DEFAULT_PORT)).append("\n");
        sb.append("- ollama_url: `").append(cfg.ollamaUrl).append("`")
                .append(mark(cfg.ollamaUrl, AppConfig.DEFAULT_OLLAMA_URL)).append("\n");
        sb.append("- model: `").append(cfg.model).append("`")
                .append(mark(cfg.model, AppConfig.DEFAULT_MODEL)).append("\n");
        sb.append("- think: `").append(cfg.think).append("`")
                .append(mark(cfg.think, AppConfig.DEFAULT_THINK)).append("\n");
        sb.append("- active model (runtime): `").append(RuntimeState.getActiveModel()).append("`")
                .append(RuntimeState.isEmbeddingMode() ? " _(embedding mode)_" : "")
                .append("\n");

        sb.append("\n### Auth\n");
        sb.append("- api_keys: ").append(cfg.apiKeys.isEmpty()
                ? "`<empty — any non-empty key accepted>`"
                : "`" + cfg.apiKeys.size() + " key(s)`").append("\n");

        sb.append("\n### LLM permissions\n");
        sb.append("- allow_llm_fetch: `").append(cfg.allowLlmFetch).append("`")
                .append(mark(cfg.allowLlmFetch, AppConfig.DEFAULT_ALLOW_LLM_FETCH)).append("\n");
        sb.append("- allow_llm_exec: `").append(cfg.allowLlmExec).append("`")
                .append(mark(cfg.allowLlmExec, AppConfig.DEFAULT_ALLOW_LLM_EXEC))
                .append(cfg.allowLlmExec ? " ⚠️" : "").append("\n");
        sb.append("- max_fetch_iterations: `").append(cfg.maxFetchIterations).append("`")
                .append(mark(cfg.maxFetchIterations, AppConfig.DEFAULT_MAX_FETCH_ITERATIONS)).append("\n");

        sb.append("\n### Database\n");
        sb.append("- allow_llm_db: `").append(cfg.allowLlmDb).append("`")
                .append(mark(cfg.allowLlmDb, AppConfig.DEFAULT_ALLOW_LLM_DB)).append("\n");
        sb.append("- allow_llm_db_write: `").append(cfg.allowLlmDbWrite).append("`")
                .append(mark(cfg.allowLlmDbWrite, AppConfig.DEFAULT_ALLOW_LLM_DB_WRITE))
                .append(cfg.allowLlmDbWrite ? " ⚠️" : "").append("\n");
        sb.append("- db_connections: ").append(dbConnectionsSummary()).append("\n");

        sb.append("\n### Long-term memory\n");
        sb.append("- embedding_model: `").append(cfg.embeddingModel).append("`")
                .append(mark(cfg.embeddingModel, AppConfig.DEFAULT_EMBEDDING_MODEL)).append("\n");
        sb.append("- memory_db_path: `").append(cfg.memoryDbPath).append("`")
                .append(mark(cfg.memoryDbPath, AppConfig.DEFAULT_MEMORY_DB_PATH)).append("\n");
        sb.append("- memory_top_k: `").append(cfg.memoryTopK).append("`")
                .append(mark(cfg.memoryTopK, AppConfig.DEFAULT_MEMORY_TOP_K)).append("\n");
        sb.append("- memory_min_score: `").append(cfg.memoryMinScore).append("`")
                .append(mark(cfg.memoryMinScore, AppConfig.DEFAULT_MEMORY_MIN_SCORE)).append("\n");
        sb.append("- allow_llm_memory: `").append(cfg.allowLlmMemory).append("`")
                .append(mark(cfg.allowLlmMemory, AppConfig.DEFAULT_ALLOW_LLM_MEMORY)).append("\n");
        sb.append("- allow_llm_memory_write: `").append(cfg.allowLlmMemoryWrite).append("`")
                .append(mark(cfg.allowLlmMemoryWrite, AppConfig.DEFAULT_ALLOW_LLM_MEMORY_WRITE)).append("\n");
        sb.append("- status: ").append(MemoryService.enabled()
                ? "✅ enabled (entries=" + MemoryService.count() + ")"
                : "❌ disabled (" + MemoryService.initError() + ")").append("\n");

        sb.append("\n### Files\n");
        sb.append("- max_file_storage_mb: `")
                .append(cfg.maxFileStorageBytes / 1024 / 1024).append("`")
                .append(mark(cfg.maxFileStorageBytes / 1024 / 1024,
                        AppConfig.DEFAULT_MAX_FILE_STORAGE_MB)).append("\n");
        sb.append("- inline_extensions: ").append(cfg.inlineExtensions.isEmpty()
                        ? "`<empty — no textual extensions> `"
                        : "`" + cfg.inlineExtensions.size() + " extension(s)`"
                        + (cfg.inlineExtensions.contains("*") ? " _(includes `*` = all)_" : ""))
                .append("\n");

        sb.append("\n_Marker legend:_ _no mark_ = explicit; ")
                .append("† = default (config.json didn't override); ")
                .append("⚠️ = potentially dangerous.\n");
        return sb.toString();
    }

    private String dbConnectionsSummary() {
        if (DbRegistry.isEmpty()) {
            return "`<none>` _(add via `db: add`, `memory: remember <name> db_connection = jdbc:…`, "
                    + "or `db_connections` in config.json)_";
        }
        return "`" + DbRegistry.size() + "` → " + DbRegistry.summaryWithSources();
    }

    /** Помечает «по умолчанию» — если значение совпало с константой DEFAULT_*. */
    private static String mark(Object actual, Object defaultValue) {
        if (actual == null && defaultValue == null) return "";
        if (actual == null || defaultValue == null) return "";
        return actual.equals(defaultValue) ? " †" : "";
    }

    // ============================================================
    //  config: check
    // ============================================================

    private String buildCheckText() {
        AppConfig cfg = AppConfig.current();
        List<String> ok = new ArrayList<>();
        List<String> warn = new ArrayList<>();
        List<String> err = new ArrayList<>();

        // port
        if (cfg.port > 0 && cfg.port <= 65535) {
            ok.add("port `" + cfg.port + "` in range 1..65535");
        } else {
            err.add("port `" + cfg.port + "` out of range 1..65535");
        }

        // ollama_url
        if (cfg.ollamaUrl == null || cfg.ollamaUrl.isBlank()) {
            err.add("ollama_url is empty");
        } else if (!cfg.ollamaUrl.startsWith("http://") && !cfg.ollamaUrl.startsWith("https://")) {
            warn.add("ollama_url `" + cfg.ollamaUrl + "` doesn't start with http:// or https://");
        } else {
            ok.add("ollama_url `" + cfg.ollamaUrl + "` looks valid");
        }

        // model
        if (cfg.model == null || cfg.model.isBlank()) {
            err.add("model is empty");
        } else {
            ok.add("model `" + cfg.model + "` set");
        }

        // api_keys
        if (cfg.apiKeys.isEmpty()) {
            warn.add("api_keys=[] — ANY non-empty key is accepted; "
                    + "for network-exposed deployments set an explicit list");
        } else {
            ok.add("api_keys: " + cfg.apiKeys.size() + " key(s)");
        }

        // dangerous flags
        if (cfg.allowLlmExec) {
            warn.add("allow_llm_exec=true — LLM can run shell commands as the proxy user; "
                    + "set to false for untrusted clients");
        }
        if (cfg.allowLlmDbWrite) {
            warn.add("allow_llm_db_write=true — LLM can INSERT/UPDATE/DELETE/DDL; "
                    + "set to false unless explicitly required");
        }

        // max_fetch_iterations
        if (cfg.maxFetchIterations < 0) {
            err.add("max_fetch_iterations=" + cfg.maxFetchIterations + " (must be >= 0)");
        } else {
            ok.add("max_fetch_iterations=" + cfg.maxFetchIterations);
        }

        // memory
        if (cfg.memoryTopK <= 0) {
            err.add("memory_top_k=" + cfg.memoryTopK + " (must be > 0)");
        } else {
            ok.add("memory_top_k=" + cfg.memoryTopK);
        }
        if (cfg.memoryMinScore < 0 || cfg.memoryMinScore > 1) {
            err.add("memory_min_score=" + cfg.memoryMinScore + " (must be 0..1)");
        } else {
            ok.add("memory_min_score=" + cfg.memoryMinScore);
        }

        // max_file_storage_mb
        long mb = cfg.maxFileStorageBytes / 1024 / 1024;
        if (mb <= 0) {
            err.add("max_file_storage_mb=" + mb + " (must be > 0)");
        } else {
            ok.add("max_file_storage_mb=" + mb);
        }

        // memory_db_path
        try {
            Path p = Paths.get(cfg.memoryDbPath).toAbsolutePath();
            Path parent = p.getParent();
            if (parent != null && !Files.exists(parent)) {
                warn.add("memory_db_path parent directory does not exist yet: " + parent
                        + " (will be created on first start)");
            } else if (parent != null && !Files.isWritable(parent)) {
                err.add("memory_db_path parent directory is not writable: " + parent);
            } else if (Files.exists(p) && !Files.isWritable(p)) {
                err.add("memory_db_path file exists but is not writable: " + p);
            } else {
                ok.add("memory_db_path `" + p + "` accessible");
            }
        } catch (Exception e) {
            err.add("memory_db_path invalid: " + e.getMessage());
        }

        // Ollama reachability (best-effort; не считаем фатальной ошибкой)
        try {
            JSONObject tags = OllamaClient.tags();
            JSONArray models = tags.optJSONArray("models");
            int n = models == null ? 0 : models.length();
            ok.add("Ollama reachable, " + n + " model(s) installed");

            // model установлена?
            if (models != null && n > 0 && cfg.model != null && !cfg.model.isBlank()) {
                boolean found = false;
                for (int i = 0; i < models.length(); i++) {
                    JSONObject m = models.optJSONObject(i);
                    if (m != null && cfg.model.equals(m.optString("name", ""))) {
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    warn.add("model `" + cfg.model + "` not found in /api/tags "
                            + "(auto-alias may kick in at runtime)");
                }
            }
            // embedding_model установлена?
            if (models != null && n > 0 && cfg.embeddingModel != null && !cfg.embeddingModel.isBlank()) {
                boolean found = false;
                for (int i = 0; i < models.length(); i++) {
                    JSONObject m = models.optJSONObject(i);
                    if (m != null && cfg.embeddingModel.equals(m.optString("name", ""))) {
                        found = true;
                        break;
                    }
                }
                if (!found) {
                    warn.add("embedding_model `" + cfg.embeddingModel + "` not found in /api/tags "
                            + "— memory search/remember will fail until installed");
                }
            }
        } catch (Exception e) {
            warn.add("Ollama not reachable at `" + cfg.ollamaUrl + "`: " + e.getMessage()
                    + " (chat/embedding won't work until reachable)");
        }

        // db_connections — проверка наличия URL
        for (DbConnectionInfo c : DbRegistry.list()) {
            if (c.url == null || c.url.isBlank()) {
                err.add("db connection `" + c.name + "` has empty url (source=" + c.source + ")");
            }
        }
        if (!DbRegistry.isEmpty()) {
            ok.add("db_connections: " + DbRegistry.size()
                    + " — run `db: test <name>` to verify connectivity");
        }

        StringBuilder sb = new StringBuilder();
        sb.append("**Config check**\n\n");
        if (err.isEmpty() && warn.isEmpty()) {
            sb.append("✅ All checks passed.\n");
        } else {
            sb.append("Errors: ").append(err.size())
                    .append(", warnings: ").append(warn.size())
                    .append(", ok: ").append(ok.size()).append("\n");
        }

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

    // ============================================================
    //  config: path
    // ============================================================

    private String buildPathText() {
        AppConfig cfg = AppConfig.current();
        StringBuilder sb = new StringBuilder();
        if (cfg.sourcePath == null) {
            sb.append("**Config source:** `<defaults>` — config.json не найден и не создан ");
            sb.append("(используются встроенные значения)\n");
        } else {
            sb.append("**Config source:** `").append(cfg.sourcePath).append("`\n");
            Path p = Paths.get(cfg.sourcePath);
            if (Files.exists(p)) {
                try {
                    sb.append("- size: ").append(Files.size(p)).append(" bytes\n");
                    sb.append("- mtime: ").append(Files.getLastModifiedTime(p).toInstant()).append("\n");
                    sb.append("- writable: ").append(Files.isWritable(p)).append("\n");
                } catch (IOException e) {
                    sb.append("- stat failed: ").append(e.getMessage()).append("\n");
                }
            } else {
                sb.append("- ⚠️ file does not exist on disk anymore\n");
            }
        }
        return sb.toString();
    }

    // ============================================================
    //  config: reload
    // ============================================================

    /**
     * Перечитывает config.json и применяет к текущему процессу те поля,
     * которые безопасно менять на лету.
     *
     * Применяются сразу (читаются через AppConfig.current() на каждом вызове):
     *   port, ollama_url, model, think,
     *   allow_llm_fetch, allow_llm_exec, max_fetch_iterations,
     *   allow_llm_db, allow_llm_db_write, db_connections,
     *   api_keys, inline_extensions, max_file_storage_mb,
     *   embedding_model, memory_top_k, memory_min_score,
     *   allow_llm_memory, allow_llm_memory_write.
     *
     * Требуют рестарта (меняются только при новом старте):
     *   - port (HttpServer уже слушает старый)
     *   - memory_db_path (MemoryStore уже открыл старое соединение)
     *
     * Side effects:
     *   - DbRegistry перезагружается из нового db_connections + накатываются
     *     memory-записи (rehydrateDbConnections) — как при старте.
     *   - MemoryService.setEmbeddingModel() вызывается, если embedding_model
     *     изменился.
     *   - RuntimeState.setActiveModel() НЕ трогаем — модель меняется
     *     отдельной командой `model:`; иначе пользователь потеряет
     *     выбранную вручную модель при каждом config: reload.
     */
    private String buildReloadText() {
        AppConfig oldCfg = AppConfig.current();
        AppConfig newCfg;
        try {
            newCfg = AppConfig.load(new String[0]);
        } catch (Exception e) {
            Log.error(LogSubsystem.CONFIG, "config reload failed: " + e.getMessage());
            return "❌ Reload failed: " + e.getMessage() + "\n"
                    + "Current config remains active.\n";
        }

        List<String> applied = new ArrayList<>();
        List<String> needsRestart = new ArrayList<>();
        List<String> unchanged = new ArrayList<>();

        // Применяем целиком — AppConfig.current() читается динамически.
        AppConfig.set(newCfg);

        // Port
        if (oldCfg.port != newCfg.port) {
            needsRestart.add("port: " + oldCfg.port + " → " + newCfg.port);
        } else {
            unchanged.add("port");
        }

        // ollama_url
        if (!oldCfg.ollamaUrl.equals(newCfg.ollamaUrl)) {
            applied.add("ollama_url: `" + oldCfg.ollamaUrl + "` → `" + newCfg.ollamaUrl + "`");
        }

        // model (runtime остаётся прежним — см. javadoc)
        if (!oldCfg.model.equals(newCfg.model)) {
            applied.add("model (config default): `" + oldCfg.model + "` → `" + newCfg.model + "` "
                    + "_(active model unchanged: `" + RuntimeState.getActiveModel()
                    + "`; use `model: <name>` to switch)_");
        }

        // think
        if (oldCfg.think != newCfg.think) {
            applied.add("think: " + oldCfg.think + " → " + newCfg.think);
        }

        // permissions
        if (oldCfg.allowLlmFetch != newCfg.allowLlmFetch)
            applied.add("allow_llm_fetch: " + oldCfg.allowLlmFetch + " → " + newCfg.allowLlmFetch);
        if (oldCfg.allowLlmExec != newCfg.allowLlmExec)
            applied.add("allow_llm_exec: " + oldCfg.allowLlmExec + " → " + newCfg.allowLlmExec);
        if (oldCfg.maxFetchIterations != newCfg.maxFetchIterations)
            applied.add("max_fetch_iterations: " + oldCfg.maxFetchIterations
                    + " → " + newCfg.maxFetchIterations);

        if (oldCfg.allowLlmDb != newCfg.allowLlmDb)
            applied.add("allow_llm_db: " + oldCfg.allowLlmDb + " → " + newCfg.allowLlmDb);
        if (oldCfg.allowLlmDbWrite != newCfg.allowLlmDbWrite)
            applied.add("allow_llm_db_write: " + oldCfg.allowLlmDbWrite + " → " + newCfg.allowLlmDbWrite);

        if (oldCfg.allowLlmMemory != newCfg.allowLlmMemory)
            applied.add("allow_llm_memory: " + oldCfg.allowLlmMemory + " → " + newCfg.allowLlmMemory);
        if (oldCfg.allowLlmMemoryWrite != newCfg.allowLlmMemoryWrite)
            applied.add("allow_llm_memory_write: " + oldCfg.allowLlmMemoryWrite
                    + " → " + newCfg.allowLlmMemoryWrite);

        // api_keys
        if (!oldCfg.apiKeys.equals(newCfg.apiKeys)) {
            applied.add("api_keys: " + oldCfg.apiKeys.size() + " → " + newCfg.apiKeys.size() + " key(s)");
        }

        // inline_extensions
        if (!oldCfg.inlineExtensions.equals(newCfg.inlineExtensions)) {
            applied.add("inline_extensions: " + oldCfg.inlineExtensions.size()
                    + " → " + newCfg.inlineExtensions.size() + " ext(s)");
        }

        // max_file_storage_mb
        if (oldCfg.maxFileStorageBytes != newCfg.maxFileStorageBytes) {
            applied.add("max_file_storage_mb: " + (oldCfg.maxFileStorageBytes / 1024 / 1024)
                    + " → " + (newCfg.maxFileStorageBytes / 1024 / 1024));
        }

        // memory_top_k / memory_min_score
        if (oldCfg.memoryTopK != newCfg.memoryTopK)
            applied.add("memory_top_k: " + oldCfg.memoryTopK + " → " + newCfg.memoryTopK);
        if (oldCfg.memoryMinScore != newCfg.memoryMinScore)
            applied.add("memory_min_score: " + oldCfg.memoryMinScore + " → " + newCfg.memoryMinScore);

        // memory_db_path — нужен рестарт
        if (!oldCfg.memoryDbPath.equals(newCfg.memoryDbPath)) {
            needsRestart.add("memory_db_path: `" + oldCfg.memoryDbPath + "` → `"
                    + newCfg.memoryDbPath + "`");
        }

        // embedding_model — переключаем через MemoryService
        if (!oldCfg.embeddingModel.equals(newCfg.embeddingModel)) {
            MemoryService.setEmbeddingModel(newCfg.embeddingModel);
            applied.add("embedding_model: `" + oldCfg.embeddingModel + "` → `"
                    + newCfg.embeddingModel + "`");
        }

        // db_connections — перезагружаем реестр и rehydrate
        DbRegistry.loadFromJson(newCfg.dbConnections);
        int rehydrated = MemoryService.rehydrateDbConnections();
        applied.add("db_connections reloaded from config + memory: "
                + (DbRegistry.isEmpty() ? "<none>" : DbRegistry.summaryWithSources())
                + (rehydrated > 0 ? " (memory: +" + rehydrated + ")" : ""));

        // Отчёт
        StringBuilder sb = new StringBuilder();
        sb.append("**Config reload**\n\n");
        sb.append("_Source:_ `").append(newCfg.sourcePath == null
                ? "<defaults>"
                : newCfg.sourcePath).append("`\n\n");

        if (applied.isEmpty() && needsRestart.isEmpty()) {
            sb.append("✅ No changes detected — current config unchanged.\n");
            return sb.toString();
        }

        if (!applied.isEmpty()) {
            sb.append("### ✅ Applied (no restart needed)\n");
            for (String a : applied) sb.append("- ").append(a).append("\n");
            sb.append("\n");
        }
        if (!needsRestart.isEmpty()) {
            sb.append("### 🔄 Requires restart\n");
            for (String n : needsRestart) sb.append("- ").append(n).append("\n");
            sb.append("\nRestart the proxy to apply these.\n\n");
        }
        if (!unchanged.isEmpty()) {
            sb.append("### ⚪ Unchanged\n");
            for (String u : unchanged) sb.append("- ").append(u).append("\n");
        }
        Log.info(LogSubsystem.CONFIG, "config reload: applied=" + applied.size()
                + ", needsRestart=" + needsRestart.size());
        return sb.toString();
    }

    // ============================================================
    //  Output
    // ============================================================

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