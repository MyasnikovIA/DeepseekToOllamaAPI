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
                RuntimeState.unpinModel();
                text = "✅ Model unpinned. Active endpoint reset to default ('"
                        + RuntimeState.DEFAULT_ENDPOINT_NAME + "').\n"
                        + "URL: `" + RuntimeState.getActiveEndpointUrl() + "`\n"
                        + "Client-sent model names will be honored again.\n";
            } else if (lower.equals("unpin") || lower.equals("release")) {
                RuntimeState.unpinModel();
                text = "✅ Model UNPINNED.\n"
                        + "Active pair remains `" + RuntimeState.getActiveEndpointName()
                        + "/" + RuntimeState.getActiveModel() + "`.\n"
                        + "Next request's client model name will be honored.\n";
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
        return "model: <model> | model:list | model:use <ep> <model> | model:add/remove/endpoints | model:unpin";
    }

    @Override
    public String getDescription() {
        return "Switch active model/endpoint or manage saved API endpoints. "
                + "**Any switch PINS the model** — subsequent chat requests use it "
                + "even if the client sends a different model name. "
                + "`model:list` — all models across all endpoints (id = \"<endpoint>/<model>\"). "
                + "`model:use <ep> <model>` — explicit select (pins). "
                + "`model:<model>` / `model:<ep>/<model>` — smart select (pins). "
                + "`model:add <name> <url> [api_key=<key>]` — save endpoint (into memory). "
                + "`model:remove <name>` — delete endpoint. "
                + "`model:endpoints` — list saved endpoints. "
                + "`model:unpin` — release the pin (keep active pair). "
                + "`model:reset` — unpin + reset endpoint to 'local'. "
                + "Size suffix `(16.2 GB)` is ignored.";
    }

    // ============================================================
    //  model:list
    // ============================================================

    private String buildModelListText() {
        List<ApiEndpointInfo> endpoints = ApiEndpointRegistry.list();

        if (endpoints.isEmpty()) {
            endpoints = List.of(new ApiEndpointInfo(
                    RuntimeState.DEFAULT_ENDPOINT_NAME,
                    RuntimeState.getActiveEndpointUrl(),
                    "", "runtime"));
        }

        String activeEp = RuntimeState.getActiveEndpointName();
        String activeModel = RuntimeState.getActiveModel();

        StringBuilder sb = new StringBuilder();
        sb.append("### 🤖 Управление моделями\n\n");
        sb.append("**Текущая активная модель:** `").append(activeEp).append("/").append(activeModel).append("`");
        if (RuntimeState.isModelPinned()) {
            sb.append(" 🔒 *(Зафиксирована)*\n");
        } else {
            sb.append(" *(Авто-выбор)*\n");
        }
        sb.append("**URL эндпоинта:** `").append(RuntimeState.getActiveEndpointUrl()).append("`\n\n");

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

            sb.append("📦 **Эндпоинт:** `").append(ep.name).append("` (").append(ep.url).append(")\n");

            // Сортируем модели по алфавиту для красоты
            models.sort((a, b) -> a.name.compareToIgnoreCase(b.name));

            for (OllamaClient.ModelInfo m : models) {
                total++;
                String caps = m.isEmbedding ? " [emb]" : "";
                boolean isActive = ep.name.equals(activeEp) && m.name.equals(activeModel);
                String marker = isActive ? " 👈 **АКТИВНА**" : "";

                sb.append("  • `").append(m.name).append("` ")
                        .append("(").append(formatSize(m.sizeBytes)).append(")")
                        .append(caps)
                        .append(marker).append("\n");
            }
            sb.append("\n");
        }

        if (total == 0 && unreachable.isEmpty()) {
            sb.append("*(Модели не найдены)*\n");
        }

        sb.append("📊 Всего: **").append(total).append("** моделей на **")
                .append(endpoints.size()).append("** эндпоинтах.\n\n");

        if (!unreachable.isEmpty()) {
            sb.append("⚠️ **Недоступные эндпоинты:**\n");
            for (String u : unreachable) {
                sb.append("  • ").append(u).append("\n");
            }
            sb.append("\n");
        }

        sb.append("💡 **Как переключить:**\n");
        sb.append("- Напишите `model:<имя_модели>` (например, `model:qwen3-coder:30b`)\n");
        sb.append("- Или `model:use <эндпоинт> <модель>`\n");
        return sb.toString();
    }

    private String buildCurrentText() {
        String ep = RuntimeState.getActiveEndpointName();
        String model = RuntimeState.getActiveModel();
        String url = RuntimeState.getActiveEndpointUrl();
        ApiEndpointInfo info = ApiEndpointRegistry.get(ep);

        StringBuilder sb = new StringBuilder();
        sb.append("**Текущий эндпоинт:** `").append(ep).append("`\n");
        sb.append("- URL: `").append(url).append("`\n");
        if (info != null) {
            sb.append("- source: `").append(info.source.isEmpty() ? "?" : info.source).append("`\n");
            sb.append("- api_key: `").append(info.maskedApiKey()).append("`\n");
        } else {
            sb.append("- *(синтезирован из config.ollama_url)*\n");
        }
        sb.append("- активная модель: `").append(model).append("`")
                .append(RuntimeState.isEmbeddingMode() ? " *(embedding mode)*" : "")
                .append("\n");
        sb.append("- зафиксирована: `").append(RuntimeState.isModelPinned()).append("`\n");
        return sb.toString();
    }

    private String buildEndpointsText() {
        List<ApiEndpointInfo> all = ApiEndpointRegistry.list();
        if (all.isEmpty()) {
            return "*(Нет сохраненных эндпоинтов)*\n\n"
                    + "Добавьте: `model:add <имя> <url> [api_key=<key>]`.\n";
        }

        String activeEp = RuntimeState.getActiveEndpointName();

        StringBuilder sb = new StringBuilder();
        sb.append("### 🌐 API Эндпоинты: ").append(all.size()).append("\n\n");
        for (ApiEndpointInfo ep : all) {
            boolean active = ep.name.equals(activeEp);
            sb.append(active ? "👉 " : "  • ");
            sb.append("**").append(ep.name).append("**\n");
            sb.append("     URL: `").append(ep.url).append("`\n");
            sb.append("     Key: `").append(ep.maskedApiKey()).append("` | Source: `").append(ep.source).append("`\n\n");
        }
        return sb.toString();
    }

    // ============================================================
    //  model:add
    // ============================================================

    private String runAdd(String args) {
        if (args.isEmpty()) {
            return "❌ Использование: `model:add <name> <url> [api_key=<key>]`\n"
                    + "Пример: `model:add openai https://api.openai.com api_key=sk-...`\n";
        }

        List<String> tokens = tokenize(args);
        if (tokens.size() < 2) {
            return "❌ Нужно минимум `<name> <url>` (опционально `api_key=<key>`).\n";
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
            return "❌ URL должен начинаться с `http://` или `https://` (получено `" + url + "`).\n";
        }

        if (ApiEndpointRegistry.get(name) != null) {
            return "❌ Эндпоинт с именем `" + name + "` уже существует.\n"
                    + "Удалите его: `model:remove " + name + "`.\n";
        }

        ApiEndpointInfo info = new ApiEndpointInfo(name, url, apiKey, "memory");
        if (!info.isValid()) {
            return "❌ Неверные данные эндпоинта (нужны имя и url).\n";
        }

        StringBuilder out = new StringBuilder();
        out.append("⏳ Проверка эндпоинта `").append(name).append("` (")
                .append(info.url).append(")…\n");

        String testResult;
        int modelCount = 0;
        try {
            JSONObject tags = OllamaClient.tags(info);
            var models = tags.optJSONArray("models");
            modelCount = models == null ? 0 : models.length();
            testResult = "✅ Доступен, найдено " + modelCount + " моделей";
        } catch (Exception e) {
            testResult = "❌ Недоступен: " + e.getMessage();
        }

        if (MemoryService.enabled()) {
            StringBuilder value = new StringBuilder();
            value.append("url=").append(info.url);
            if (!info.apiKey.isEmpty()) value.append(" api_key=").append(info.apiKey);

            MemoryService.Result r = MemoryService.remember(
                    name, value.toString(), "api_endpoint", null);
            if (!r.ok) {
                return out + "❌ Ошибка сохранения в память: " + r.message + "\n";
            }
            out.append("✅ Эндпоинт `").append(name).append("` добавлен.\n")
                    .append("- URL: `").append(info.url).append("`\n")
                    .append("- api_key: `").append(info.maskedApiKey()).append("`\n")
                    .append("- Тест: ").append(testResult).append("\n")
                    .append("📦 Сохранено в долговременную память (переживет перезапуск).\n");
        } else {
            ApiEndpointRegistry.put(new ApiEndpointInfo(name, info.url, info.apiKey, "runtime"));
            out.append("✅ Эндпоинт `").append(name).append("` добавлен *(только на сессию — память отключена)*.\n")
                    .append("- URL: `").append(info.url).append("`\n")
                    .append("- api_key: `").append(info.maskedApiKey()).append("`\n")
                    .append("- Тест: ").append(testResult).append("\n");
        }

        out.append("\nПереключиться на него: `model:use ").append(name).append(" <model>`\n");
        if (modelCount == 0) {
            out.append("⚠️ Модели не найдены — проверьте URL/api_key или установите модели.\n");
        }
        return out.toString();
    }

    // ============================================================
    //  model:remove
    // ============================================================

    private String runRemove(String args) {
        if (args.isEmpty()) {
            return "❌ Использование: `model:remove <name>`\n";
        }
        String name = tokenize(args).get(0);
        ApiEndpointInfo ep = ApiEndpointRegistry.get(name);
        if (ep == null) {
            return "❌ Эндпоинт не найден: `" + name + "`\n";
        }

        boolean isMemory = "memory".equals(ep.source);

        if (isMemory && MemoryService.enabled()) {
            boolean ok = MemoryService.forget(name);
            if (!ok) {
                return "❌ Не удалось забыть `" + name + "` из долговременной памяти.\n";
            }
            if (name.equals(RuntimeState.getActiveEndpointName())) {
                RuntimeState.clearActiveEndpoint();
                RuntimeState.unpinModel();
            }
            return "✅ Эндпоинт `" + name + "` удален из долговременной памяти.\n"
                    + "Он больше не восстановится при перезапуске.\n";
        }

        ApiEndpointRegistry.remove(name);

        if (name.equals(RuntimeState.getActiveEndpointName())) {
            RuntimeState.clearActiveEndpoint();
            RuntimeState.unpinModel();
            return "✅ Эндпоинт `" + name + "` удален (был активным). "
                    + "Активный эндпоинт сброшен на дефолтный, модель разфиксирована.\n";
        }
        return "✅ Эндпоинт `" + name + "` удален из памяти"
                + ("config".equals(ep.source)
                ? " *(он вернется из config.json при следующем перезапуске — отредактируйте config.json чтобы удалить навсегда)*.\n"
                : ".\n");
    }

    // ============================================================
    //  model:use
    // ============================================================

    private String runUse(String args) {
        List<String> tokens = tokenize(args);
        if (tokens.size() < 2) {
            return "❌ Использование: `model:use <endpoint> <model>`\n"
                    + "Пример: `model:use openai gpt-4o`\n";
        }

        String endpoint = tokens.get(0);
        String modelRaw = tokens.get(1);
        String model = stripSizeSuffix(modelRaw);

        ApiEndpointInfo ep = ApiEndpointRegistry.get(endpoint);
        if (ep == null) {
            return "❌ Эндпоинт не найден: `" + endpoint + "`\n"
                    + "Добавьте: `model:add " + endpoint + " <url> [api_key=<key>]`\n"
                    + "Список: `model:endpoints`\n";
        }

        List<OllamaClient.ModelInfo> installed;
        try {
            installed = OllamaClient.getModelsInfo(ep);
        } catch (Exception e) {
            return "❌ Нет связи с эндпоинтом `" + endpoint + "` (" + ep.url + "): "
                    + e.getMessage() + "\n";
        }

        boolean found = installed.stream().anyMatch(m -> m.name.equals(model));
        if (!found) {
            StringBuilder sb = new StringBuilder();
            sb.append("❌ Модель `").append(model)
                    .append("` не найдена на эндпоинте `").append(endpoint).append("`.\n\n");
            sb.append("Доступные модели:\n");
            for (OllamaClient.ModelInfo m : installed) {
                sb.append("- `").append(m.name).append("` ")
                        .append("(").append(formatSize(m.sizeBytes)).append(")\n");
            }
            return sb.toString();
        }

        boolean forceEmb = model.toLowerCase(Locale.ROOT).contains("embed")
                || model.toLowerCase(Locale.ROOT).contains("bert");
        // === Ключевое изменение: PIN ===
        RuntimeState.setActiveModelPinned(model, endpoint, forceEmb);

        return "✅ Успешно переключено на: `" + endpoint + "/" + model + "` 🔒 (Pinned)\n\n"
                + "• URL: `" + ep.url + "`\n"
                + "• api_key: `" + ep.maskedApiKey() + "`\n"
                + "\n*Имя модели, отправляемое клиентом, теперь будет игнорироваться. "
                + "Чтобы вернуть автоматический выбор, введите `model:unpin`.*\n";
    }

    // ============================================================
    //  model:<model>
    // ============================================================

    private String runSelectModel(String raw) {
        String arg = stripSizeSuffix(raw);
        if (arg.isEmpty()) {
            return "❌ Использование: `model:<model>` или `model:<endpoint>/<model>`.\n"
                    + "Список: `model:list`.\n";
        }

        int slash = arg.indexOf('/');
        if (slash > 0 && slash < arg.length() - 1) {
            String candidateEp = arg.substring(0, slash).trim();
            String candidateModel = arg.substring(slash + 1).trim();
            if (ApiEndpointRegistry.get(candidateEp) != null) {
                return runUse(candidateEp + " " + candidateModel);
            }
        }

        String activeEp = RuntimeState.getActiveEndpointName();
        ApiEndpointInfo activeInfo = ApiEndpointRegistry.get(activeEp);
        if (activeInfo == null) {
            activeInfo = new ApiEndpointInfo(activeEp,
                    RuntimeState.getActiveEndpointUrl(), "", "runtime");
        }

        List<ApiEndpointInfo> all = new ArrayList<>(ApiEndpointRegistry.list());
        boolean activeInList = all.stream().anyMatch(e -> e.name.equals(activeEp));
        if (!activeInList) all.add(0, activeInfo);

        List<String> matches = new ArrayList<>();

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
            sb.append("❌ Модель `").append(arg).append("` не найдена ни на одном эндпоинте.\n\n");
            sb.append("Введите `model:list` чтобы увидеть доступные модели.\n");
            return sb.toString();
        }

        if (matches.size() == 1) {
            String[] parts = matches.get(0).split("\t", 2);
            return runUse(parts[0] + " " + parts[1]);
        }

        // Несколько endpoint'ов — предпочитаем активный, если модель на нём есть
        String activeMatch = null;
        for (String m : matches) {
            if (m.startsWith(activeEp + "\t")) { activeMatch = m; break; }
        }
        if (activeMatch != null) {
            String[] parts = activeMatch.split("\t", 2);
            return runUse(parts[0] + " " + parts[1]);
        }

        StringBuilder sb = new StringBuilder();
        sb.append("⚠️ Модель `").append(arg)
                .append("` доступна на нескольких эндпоинтах.\n")
                .append("Уточните: `model:use <endpoint> ").append(arg).append("`\n\n")
                .append("Найдена на:\n");
        for (String m : matches) {
            String[] parts = m.split("\t", 2);
            sb.append("- эндпоинт `").append(parts[0]).append("`\n");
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