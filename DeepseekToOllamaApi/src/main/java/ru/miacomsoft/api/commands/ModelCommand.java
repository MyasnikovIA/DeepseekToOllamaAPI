package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONObject;
import ru.miacomsoft.api.core.ApiEndpointInfo;
import ru.miacomsoft.api.core.ApiEndpointRegistry;
import ru.miacomsoft.api.core.OllamaClient;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Команда "model:" — управление активной моделью и API-endpoint'ами.
 *
 *   model:                                   — синоним model:list
 *   model:list                               — все модели со ВСЕХ endpoint'ов
 *   model:current                            — текущая пара endpoint/model
 *   model:endpoints                          — список сохранённых endpoint'ов
 *   model:add <name> <url> [api_key=<key>]   — добавить точку подключения
 *                                              (в память, если доступна)
 *   model:remove <name>                      — удалить точку подключения
 *   model:use <endpoint> <model>             — переключить endpoint + модель
 *   model:reset                              — сбросить endpoint на "local"
 *   model:<model>                            — выбрать модель на текущем endpoint
 *                                              (если модель есть только на одном
 *                                              endpoint'е — переключится и на него)
 *   model:<endpoint>/<model>                 — выбрать модель с явным endpoint'ом
 *
 * Все id моделей в `model:list` выводятся в формате "<endpoint>/<model>".
 * Пометка **(active)** ставится напротив выбранной в данный момент пары.
 */
public class ModelCommand implements Command {

    @Override
    public boolean matches(String input) {
        return input.toLowerCase(Locale.ROOT).startsWith("model:");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
        String args = input.length() > 6 ? input.substring(6).trim() : "";
        String lower = args.toLowerCase(Locale.ROOT);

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
            if (args.isEmpty() || lower.equals("list")) {
                text = buildModelListText();
            } else if (lower.equals("current")) {
                text = buildCurrentText();
            } else if (lower.equals("endpoints") || lower.equals("list-endpoints")) {
                text = buildEndpointsText();
            } else if (lower.equals("reset")) {
                RuntimeState.clearActiveEndpoint();
                text = "✅ Active endpoint reset to default ('"
                        + RuntimeState.DEFAULT_ENDPOINT_NAME + "').\n"
                        + "URL: `" + RuntimeState.getActiveEndpointUrl() + "`\n";
            } else if (lower.startsWith("add ")) {
                text = runAdd(args.substring(4).trim());
            } else if (lower.startsWith("remove ")) {
                text = runRemove(args.substring(7).trim());
            } else if (lower.startsWith("use ")) {
                text = runUse(args.substring(4).trim());
            } else {
                text = runSelectModel(args.trim());
            }

            sse.textDelta(text);
            sse.finish("end_turn");
        } catch (Exception e) {
            Log.error(LogSubsystem.MSG, "ModelCommand failed: " + e.getMessage());
            sse.fail("Model command failed: " + e.getMessage());
        }
    }

    @Override
    public String getName() {
        return "model: <model> | model:list | model:use <ep> <model> | model:add/remove/endpoints";
    }

    @Override
    public String getDescription() {
        return "Switch active model/endpoint or manage saved API endpoints. "
                + "`model:list` — все модели со всех endpoint'ов (id = \"<endpoint>/<model>\"). "
                + "`model:use <ep> <model>` — явный выбор. "
                + "`model:add <name> <url> [api_key=<key>]` — сохранить точку (в памяти). "
                + "`model:remove <name>` — удалить. "
                + "`model:endpoints` — список сохранённых точек. "
                + "`model:reset` — вернуть endpoint на 'local'. "
                + "`model:<model>` — выбрать модель; если имя уникально среди endpoint'ов, "
                + "endpoint переключится автоматически. "
                + "`model:<ep>/<model>` — явный endpoint+модель. "
                + "Суффикс размера `(16.2 GB)` в имени игнорируется.";
    }

    // ============================================================
    //  model:list
    // ============================================================

    private String buildModelListText() {
        List<ApiEndpointInfo> endpoints = ApiEndpointRegistry.list();

        // Активный псевдо-endpoint "local", если его нет в реестре:
        if (endpoints.isEmpty()) {
            endpoints = List.of(new ApiEndpointInfo(
                    RuntimeState.DEFAULT_ENDPOINT_NAME,
                    RuntimeState.getActiveEndpointUrl(),
                    "", "runtime"));
        }

        String activeEp = RuntimeState.getActiveEndpointName();
        String activeModel = RuntimeState.getActiveModel();

        StringBuilder sb = new StringBuilder();
        sb.append("**Current active:** `").append(activeEp).append("/")
                .append(activeModel).append("`\n");
        sb.append("**Endpoint URL:** `").append(RuntimeState.getActiveEndpointUrl()).append("`\n\n");

        sb.append("| Endpoint | Model | Size | Caps | |\n");
        sb.append("|---|---|---|---|---|\n");

        int total = 0;
        List<String> unreachable = new ArrayList<>();

        for (ApiEndpointInfo ep : endpoints) {
            List<OllamaClient.ModelInfo> models;
            try {
                models = OllamaClient.getModelsInfo(ep);
            } catch (Exception e) {
                unreachable.add(ep.name + " (" + ep.url + "): " + e.getMessage());
                continue;
            }
            if (models.isEmpty()) {
                unreachable.add(ep.name + " (" + ep.url + "): no models or unreachable");
                continue;
            }

            for (OllamaClient.ModelInfo m : models) {
                total++;
                String caps = m.isEmbedding ? "emb" : capsOf(m.name);

                boolean isActive = ep.name.equals(activeEp) && m.name.equals(activeModel);
                String marker = isActive ? "**(active)**" : "";

                sb.append("| `").append(ep.name).append("` ")
                        .append("| `").append(m.name).append("` ")
                        .append("| ").append(formatSize(m.sizeBytes))
                        .append(" | ").append(caps)
                        .append(" | ").append(marker).append(" |\n");
            }
        }

        if (total == 0 && unreachable.isEmpty()) {
            sb.append("*(no models found anywhere)*\n");
        }

        sb.append("\nTotal: **").append(total).append("** model(s) across **")
                .append(endpoints.size()).append("** endpoint(s).\n");

        if (!unreachable.isEmpty()) {
            sb.append("\n### ⚠️ Unreachable endpoints\n");
            for (String u : unreachable) {
                sb.append("- ").append(u).append("\n");
            }
        }

        sb.append("\nSwitch: `model:use <endpoint> <model>` ")
                .append("или `model:<model>` (если модель уникальна).\n");
        return sb.toString();
    }

    private static String capsOf(String modelName) {
        String lower = modelName.toLowerCase(Locale.ROOT);
        if (lower.contains("llava") || lower.contains("vision")
                || lower.contains("bakllava") || lower.contains("moondream")) {
            return "txt, img";
        }
        return "txt";
    }

    private String buildCurrentText() {
        String ep = RuntimeState.getActiveEndpointName();
        String model = RuntimeState.getActiveModel();
        String url = RuntimeState.getActiveEndpointUrl();
        ApiEndpointInfo info = ApiEndpointRegistry.get(ep);

        StringBuilder sb = new StringBuilder();
        sb.append("**Active endpoint:** `").append(ep).append("`\n");
        sb.append("- URL: `").append(url).append("`\n");
        if (info != null) {
            sb.append("- source: `").append(info.source.isEmpty() ? "?" : info.source).append("`\n");
            sb.append("- api_key: `").append(info.maskedApiKey()).append("`\n");
        } else {
            sb.append("- *(synthesized from config.ollama_url; not saved in registry)*\n");
        }
        sb.append("- active model: `").append(model).append("`")
                .append(RuntimeState.isEmbeddingMode() ? " *(embedding mode)*" : "")
                .append("\n");
        return sb.toString();
    }

    private String buildEndpointsText() {
        List<ApiEndpointInfo> all = ApiEndpointRegistry.list();
        if (all.isEmpty()) {
            return "*(no api endpoints saved)*\n\n"
                    + "Add one: `model:add <name> <url> [api_key=<key>]`.\n"
                    + "Or declare in config.json → \"api_endpoints\": [...]\n";
        }

        String activeEp = RuntimeState.getActiveEndpointName();

        StringBuilder sb = new StringBuilder();
        sb.append("**API endpoints:** ").append(all.size()).append("\n\n");
        sb.append("| Endpoint | URL | api_key | source | active |\n");
        sb.append("|---|---|---|---|---|\n");
        for (ApiEndpointInfo ep : all) {
            boolean active = ep.name.equals(activeEp);
            sb.append("| `").append(ep.name).append("` ")
                    .append("| `").append(ep.url).append("` ")
                    .append("| `").append(ep.maskedApiKey()).append("` ")
                    .append("| ").append(sourceLabel(ep.source))
                    .append(" | ").append(active ? "✅" : "").append(" |\n");
        }
        sb.append("\nManage: `model:add`, `model:remove`, `model:use`.\n");
        return sb.toString();
    }

    // ============================================================
    //  model:add
    // ============================================================

    private String runAdd(String args) {
        if (args.isEmpty()) {
            return "❌ Usage: `model:add <name> <url> [api_key=<key>]`\n"
                    + "Example: `model:add openai https://api.openai.com api_key=sk-...`\n";
        }

        List<String> tokens = tokenize(args);
        if (tokens.size() < 2) {
            return "❌ Need at least `<name> <url>` (optionally `api_key=<key>`).\n";
        }

        String name = tokens.get(0);
        String url = tokens.get(1);
        String apiKey = "";

        for (int i = 2; i < tokens.size(); i++) {
            String t = tokens.get(i);
            int eq = t.indexOf('=');
            if (eq <= 0) continue;
            String k = t.substring(0, eq).toLowerCase(Locale.ROOT);
            String v = t.substring(eq + 1);
            if (k.equals("api_key") || k.equals("apikey") || k.equals("key")
                    || k.equals("token")) {
                apiKey = v;
            }
        }

        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return "❌ URL must start with `http://` or `https://` (got `" + url + "`).\n";
        }

        if (ApiEndpointRegistry.get(name) != null) {
            return "❌ Endpoint with name `" + name + "` already exists.\n"
                    + "Remove first: `model:remove " + name + "`.\n";
        }

        ApiEndpointInfo info = new ApiEndpointInfo(name, url, apiKey, "memory");
        if (!info.isValid()) {
            return "❌ Invalid endpoint info (name and url required).\n";
        }

        StringBuilder out = new StringBuilder();
        out.append("⏳ Testing endpoint `").append(name).append("` (")
                .append(info.url).append(")…\n");

        String testResult;
        int modelCount = 0;
        try {
            JSONObject tags = OllamaClient.tags(info);
            var models = tags.optJSONArray("models");
            modelCount = models == null ? 0 : models.length();
            testResult = "✅ reachable, " + modelCount + " model(s) installed";
        } catch (Exception e) {
            testResult = "❌ unreachable: " + e.getMessage();
        }

        if (MemoryService.enabled()) {
            StringBuilder value = new StringBuilder();
            value.append("url=").append(info.url);
            if (!info.apiKey.isEmpty()) value.append(" api_key=").append(info.apiKey);

            MemoryService.Result r = MemoryService.remember(
                    name, value.toString(), "api_endpoint", null);
            if (!r.ok) {
                return out + "❌ Failed to store in memory: " + r.message + "\n";
            }
            out.append("✅ Endpoint `").append(name).append("` added.\n")
                    .append("- URL: `").append(info.url).append("`\n")
                    .append("- api_key: `").append(info.maskedApiKey()).append("`\n")
                    .append("- Test: ").append(testResult).append("\n")
                    .append("📦 Saved to long-term memory — will survive proxy restarts.\n");
        } else {
            ApiEndpointRegistry.put(new ApiEndpointInfo(name, info.url, info.apiKey, "runtime"));
            out.append("✅ Endpoint `").append(name).append("` added *(session only — memory disabled)*.\n")
                    .append("- URL: `").append(info.url).append("`\n")
                    .append("- api_key: `").append(info.maskedApiKey()).append("`\n")
                    .append("- Test: ").append(testResult).append("\n");
        }

        out.append("\nSwitch to it: `model:use ").append(name).append(" <model>`\n");
        if (modelCount == 0) {
            out.append("⚠️ No models detected — check URL/api_key or install models on that endpoint.\n");
        }
        return out.toString();
    }

    // ============================================================
    //  model:remove
    // ============================================================

    private String runRemove(String args) {
        if (args.isEmpty()) {
            return "❌ Usage: `model:remove <name>`\n";
        }
        String name = tokenize(args).get(0);
        ApiEndpointInfo ep = ApiEndpointRegistry.get(name);
        if (ep == null) {
            return "❌ Endpoint not found: `" + name + "`\n";
        }

        boolean isMemory = "memory".equals(ep.source);

        if (isMemory && MemoryService.enabled()) {
            boolean ok = MemoryService.forget(name);
            if (!ok) {
                return "❌ Failed to forget `" + name + "` from long-term memory.\n";
            }
            return "✅ Endpoint `" + name + "` removed from long-term memory.\n"
                    + "It will not be restored on restart.\n";
        }

        ApiEndpointRegistry.remove(name);

        if (name.equals(RuntimeState.getActiveEndpointName())) {
            RuntimeState.clearActiveEndpoint();
            return "✅ Endpoint `" + name + "` removed (was active). "
                    + "Active endpoint reset to default.\n";
        }
        return "✅ Endpoint `" + name + "` removed from in-memory registry"
                + ("config".equals(ep.source)
                ? " *(it will be re-added from config.json on next restart — "
                + "edit config.json to remove it permanently)*.\n"
                : ".\n");
    }

    // ============================================================
    //  model:use
    // ============================================================

    private String runUse(String args) {
        List<String> tokens = tokenize(args);
        if (tokens.size() < 2) {
            return "❌ Usage: `model:use <endpoint> <model>`\n"
                    + "Example: `model:use openai gpt-4o`\n";
        }

        String endpoint = tokens.get(0);
        String modelRaw = tokens.get(1);
        String model = stripSizeSuffix(modelRaw);

        ApiEndpointInfo ep = ApiEndpointRegistry.get(endpoint);
        if (ep == null) {
            return "❌ Endpoint not found: `" + endpoint + "`\n"
                    + "Add: `model:add " + endpoint + " <url> [api_key=<key>]`\n"
                    + "List: `model:endpoints`\n";
        }

        List<OllamaClient.ModelInfo> installed;
        try {
            installed = OllamaClient.getModelsInfo(ep);
        } catch (Exception e) {
            return "❌ Cannot reach endpoint `" + endpoint + "` (" + ep.url + "): "
                    + e.getMessage() + "\n";
        }

        boolean found = installed.stream().anyMatch(m -> m.name.equals(model));
        if (!found) {
            StringBuilder sb = new StringBuilder();
            sb.append("❌ Model `").append(model)
                    .append("` not found on endpoint `").append(endpoint).append("`.\n\n");
            sb.append("Available models on `").append(endpoint).append("`:\n");
            for (OllamaClient.ModelInfo m : installed) {
                sb.append("- `").append(m.name).append("` ")
                        .append("(").append(formatSize(m.sizeBytes)).append(")\n");
            }
            return sb.toString();
        }

        boolean forceEmb = model.toLowerCase(Locale.ROOT).contains("embed")
                || model.toLowerCase(Locale.ROOT).contains("bert");
        RuntimeState.setActiveModel(model, endpoint, forceEmb);

        return "✅ Switched to `" + endpoint + "/" + model + "`"
                + (RuntimeState.isEmbeddingMode() ? " *(embedding mode)*" : "") + "\n"
                + "- endpoint URL: `" + ep.url + "`\n"
                + "- api_key: `" + ep.maskedApiKey() + "`\n";
    }

    // ============================================================
    //  model:<model>  (умное переключение)
    // ============================================================

    private String runSelectModel(String raw) {
        String arg = stripSizeSuffix(raw);
        if (arg.isEmpty()) {
            return "❌ Usage: `model:<model>` or `model:<endpoint>/<model>`.\n"
                    + "List: `model:list`.\n";
        }

        // 1) Явный формат <endpoint>/<model>
        int slash = arg.indexOf('/');
        if (slash > 0 && slash < arg.length() - 1) {
            String candidateEp = arg.substring(0, slash).trim();
            String candidateModel = arg.substring(slash + 1).trim();
            if (ApiEndpointRegistry.get(candidateEp) != null) {
                return runUse(candidateEp + " " + candidateModel);
            }
        }

        // 2) Текущий endpoint — если модель там есть
        String activeEp = RuntimeState.getActiveEndpointName();
        ApiEndpointInfo activeInfo = ApiEndpointRegistry.get(activeEp);
        if (activeInfo == null) {
            activeInfo = new ApiEndpointInfo(activeEp,
                    RuntimeState.getActiveEndpointUrl(), "", "runtime");
        }

        // Сканируем ВСЕ endpoint'ы
        List<ApiEndpointInfo> all = new ArrayList<>(ApiEndpointRegistry.list());
        boolean activeInList = all.stream().anyMatch(e -> e.name.equals(activeEp));
        if (!activeInList) all.add(0, activeInfo);

        List<String> matches = new ArrayList<>(); // "<ep>\t<model>"

        for (ApiEndpointInfo ep : all) {
            List<OllamaClient.ModelInfo> models;
            try {
                models = OllamaClient.getModelsInfo(ep);
            } catch (Exception e) {
                continue;
            }
            for (OllamaClient.ModelInfo m : models) {
                if (m.name.equals(arg)) {
                    matches.add(ep.name + "\t" + m.name);
                }
            }
        }

        if (matches.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            sb.append("❌ Model `").append(arg).append("` not found on any endpoint.\n\n");
            sb.append("Run `model:list` to see available models.\n");
            return sb.toString();
        }

        if (matches.size() == 1) {
            String[] parts = matches.get(0).split("\t", 2);
            return runUse(parts[0] + " " + parts[1]);
        }

        // Модель есть в нескольких endpoint'ах — просим уточнить
        StringBuilder sb = new StringBuilder();
        sb.append("⚠️ Model `").append(arg)
                .append("` is available on multiple endpoints.\n")
                .append("Please specify: `model:use <endpoint> ").append(arg).append("`\n\n")
                .append("Found on:\n");
        for (String m : matches) {
            String[] parts = m.split("\t", 2);
            sb.append("- endpoint `").append(parts[0]).append("`\n");
        }
        return sb.toString();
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

    private static String stripSizeSuffix(String model) {
        if (model == null) return "";
        return model.replaceAll("\\s*\\([\\d.]+\\s*[GMKT]B\\)$", "").trim();
    }

    private static String formatSize(long bytes) {
        if (bytes <= 0) return "unknown";
        double gb = bytes / 1024.0 / 1024.0 / 1024.0;
        if (gb >= 1.0) {
            return String.format(Locale.ROOT, "%.2f GB", gb);
        } else {
            return String.format(Locale.ROOT, "%.0f MB", gb * 1024);
        }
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
}