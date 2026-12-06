package ru.miacomsoft.api.anthropic;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.core.FetchOrchestrator;
import ru.miacomsoft.api.core.FileRegistry;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;
import ru.miacomsoft.api.core.OllamaClient;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.commands.CommandRouter;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.hermes.HermesPrompt;
import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.utils.SseWriter;
import ru.miacomsoft.api.utils.UrlFetcher;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class AnthropicMessagesHandler {

    private static final long MAX_BODY_BYTES = 10L * 1024 * 1024;

    private static final int MAX_ASSISTANT_CHARS       = 4000;
    private static final int MAX_USER_CHARS            = 8000;
    private static final int MAX_USER_CHARS_WITH_FILES = 64000;
    private static final int MAX_INLINE_FILE_CHARS     = 15000;
    private static final int MAX_PROMPT_CHARS          = 6000;
    private static final int MIN_KEEP_MESSAGES         = 4;

    private static final long MODEL_CACHE_TTL_MS = 5_000L;
    private static volatile long modelCacheExpiresAt = 0L;
    private static volatile List<OllamaClient.ModelInfo> modelCache = Collections.emptyList();

    private AnthropicMessagesHandler() {}

    private record ResolvedModel(String requested, String resolved) {}

    public static void handle(HttpExchange ex) throws IOException {
        Http.setCors(ex);
        if (!Http.gate(ex)) return;
        if (!"POST".equalsIgnoreCase(ex.getRequestMethod())) {
            Http.writeError(ex, 405, "method not allowed");
            return;
        }

        String body;
        try (var is = ex.getRequestBody()) {
            body = Http.readBody(is, MAX_BODY_BYTES);
        } catch (IOException e) {
            Http.writeError(ex, 413, "request body too large or read failed: " + e.getMessage());
            return;
        }

        JSONObject req;
        try {
            req = new JSONObject(body);
        } catch (Exception e) {
            Http.writeError(ex, 400, "invalid json: " + e.getMessage());
            return;
        }

        String lastUserText = getLastUserText(req);

        ResolvedModel model = resolveRequestedModel(req);

        JSONArray tools = sanitizeTools(req.optJSONArray("tools"));
        tools = maybeInjectDbTool(tools);
        tools = maybeInjectMemoryTools(tools);
        boolean isToolMode = tools != null && tools.length() > 0;

        boolean visiblePath = lastUserText != null && CommandRouter.isVisibleExpander(lastUserText);

        if (!visiblePath && lastUserText != null) {
            try {
                String expanded = CommandRouter.tryExpandContext(lastUserText, false, null);
                if (expanded != null) {
                    int nl = lastUserText.indexOf('\n');
                    String query = nl < 0 ? "" : lastUserText.substring(nl + 1).trim();
                    String newContent = query.isEmpty() ? expanded : expanded + "\n\n" + query;
                    replaceLastUserContent(req, newContent);
                    lastUserText = newContent;
                    Log.info(LogSubsystem.MSG, "context expansion: "
                            + expanded.length() + " chars injected into last user message");
                }
            } catch (IOException e) {
                Http.writeError(ex, 400, "context expansion failed: " + e.getMessage());
                return;
            }
        }

        if (!visiblePath && lastUserText != null && CommandRouter.tryExecute(ex, lastUserText)) {
            return;
        }

        if (isEmbeddingModel(model.resolved()) && lastUserText != null && !lastUserText.trim().isEmpty()) {
            handleEmbedding(ex, model, lastUserText);
            return;
        }

        boolean clientThinking = false;
        JSONObject thinkingObj = req.optJSONObject("thinking");
        if (thinkingObj != null && "enabled".equalsIgnoreCase(thinkingObj.optString("type", ""))) {
            clientThinking = true;
        }
        boolean think = AppConfig.current().think && clientThinking;

        ParsedInput parsed;
        try {
            parsed = parseInput(req, isToolMode);
        } catch (InvalidRequest ir) {
            Http.writeError(ex, 400, ir.getMessage());
            return;
        }

        if (parsed.ollamaMessages.isEmpty()) {
            Http.writeError(ex, 400, "no user content (text or files)");
            return;
        }

        String modelLabel = model.requested().equals(model.resolved())
                ? model.requested()
                : model.requested() + " → " + model.resolved();
        Log.info(LogSubsystem.MSG, "in messages=" + parsed.historyCount
                + ", omitted=" + parsed.omittedCount
                + ", out ollama messages=" + parsed.ollamaMessages.length()
                + ", inlineDocs=" + parsed.inlineDocCount
                + ", think=" + think
                + ", model=" + modelLabel
                + ", isToolMode=" + isToolMode
                + ", visiblePath=" + visiblePath);

        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);
        OutputStream os = ex.getResponseBody();

        SseWriter sse = new SseWriter(os);

        if (visiblePath) {
            sse.startMessage(model.requested());
            try {
                int nl = lastUserText.indexOf('\n');
                String query = nl < 0 ? "" : lastUserText.substring(nl + 1).trim();

                String expanded = CommandRouter.tryExpandContext(lastUserText, false, sse::textDelta);

                String newContent = query.isEmpty() ? expanded : expanded + "\n\n" + query;
                replaceLastUserContent(req, newContent);

                parsed = parseInput(req, isToolMode);

                sse.textDelta("\n\n---\n\n");
            } catch (Exception e) {
                Log.error(LogSubsystem.MSG, "visible expander failed: " + e.getMessage());
                sse.fail("visible expander failed: " + e.getMessage());
                return;
            }
        }

        try {
            FetchOrchestrator.Result res = FetchOrchestrator.run(
                    parsed.ollamaMessages,
                    tools,
                    model.resolved(),
                    model.requested(),
                    think,
                    sse,
                    sse::isClosed,
                    visiblePath,
                    new AnthropicDirectiveExtractor()
            );
            Log.info(LogSubsystem.MSG, "orchestrator finished: completed=" + res.completed
                    + ", iterations=" + res.iterations
                    + ", error=" + (res.error == null ? "<none>" : res.error));
        } catch (Exception e) {
            Log.error(LogSubsystem.MSG, "orchestrator crashed: " + e.getMessage());
            if (!sse.isClosed()) sse.fail("orchestrator crashed: " + e.getMessage());
        }
    }

    // ============================================================
    //  Санитизация инструментов
    // ============================================================
    private static JSONArray sanitizeTools(JSONArray originalTools) {
        if (originalTools == null) return null;
        JSONArray clean = new JSONArray();

        for (int i = 0; i < originalTools.length(); i++) {
            JSONObject t = originalTools.optJSONObject(i);
            if (t == null) continue;

            String type = t.optString("type", "");
            if (!"function".equals(type)) {
                Log.warn(LogSubsystem.MSG, "Dropping unsupported tool type: " + type);
                continue;
            }

            JSONObject fn = t.optJSONObject("function");
            if (fn == null) {
                Log.warn(LogSubsystem.MSG, "Dropping tool without function object");
                continue;
            }

            String name = fn.optString("name", "");
            if (name.isEmpty()) {
                Log.warn(LogSubsystem.MSG, "Dropping tool without name");
                continue;
            }

            Object paramsObj = fn.opt("parameters");
            if (!(paramsObj instanceof JSONObject)) {
                JSONObject params = new JSONObject();
                params.put("type", "object");
                params.put("properties", new JSONObject());
                fn.put("parameters", params);
            }

            JSONObject cleanTool = new JSONObject();
            cleanTool.put("type", "function");
            cleanTool.put("function", fn);
            clean.put(cleanTool);
        }
        return clean;
    }

    private static JSONArray maybeInjectDbTool(JSONArray tools) {
        AppConfig cfg = AppConfig.current();
        if (!cfg.allowLlmDb) return tools;
        if (DbRegistry.isEmpty()) return tools;
        if (tools == null || tools.length() == 0) return tools;

        for (int i = 0; i < tools.length(); i++) {
            JSONObject t = tools.optJSONObject(i);
            if (t == null) continue;
            JSONObject fn = t.optJSONObject("function");
            if (fn != null && "query_database".equals(fn.optString("name", ""))) {
                return tools;
            }
        }

        JSONObject tool = new JSONObject();
        tool.put("type", "function");

        JSONObject fn = new JSONObject();
        fn.put("name", "query_database");
        fn.put("description",
                "Execute a SQL query against a named database connection registered in the proxy. "
                        + "See DATABASES block in the system prompt for available connections. "
                        + (cfg.allowLlmDbWrite ? "Write queries allowed." : "Read-only: SELECT/SHOW/DESCRIBE only."));

        JSONObject params = new JSONObject();
        params.put("type", "object");

        JSONObject props = new JSONObject();
        JSONObject conn = new JSONObject();
        conn.put("type", "string");
        conn.put("description", "Connection name from the DATABASES list (e.g. \"prod\")");
        props.put("connection", conn);

        JSONObject sql = new JSONObject();
        sql.put("type", "string");
        sql.put("description", "SQL query (SELECT/SHOW/DESCRIBE or DML if allowed)");
        props.put("sql", sql);

        params.put("properties", props);

        JSONArray required = new JSONArray();
        required.put("connection");
        required.put("sql");
        params.put("required", required);

        fn.put("parameters", params);
        tool.put("function", fn);

        JSONArray result = new JSONArray();
        for (int i = 0; i < tools.length(); i++) result.put(tools.get(i));
        result.put(tool);

        Log.info(LogSubsystem.MSG, "auto-injected tool: query_database (anthropic)");
        return result;
    }

    /**
     * Симметрично OpenAIChatHandler: добавляет recall_memory (и optionally
     * remember_memory) в tools[], если allow_llm_memory=true, MemoryService активен
     * и клиент уже в tool-режиме.
     */
    private static JSONArray maybeInjectMemoryTools(JSONArray tools) {
        AppConfig cfg = AppConfig.current();
        if (!cfg.allowLlmMemory) return tools;
        if (!MemoryService.enabled()) return tools;
        if (tools == null || tools.length() == 0) return tools;

        boolean hasRecall = false;
        boolean hasRemember = false;
        for (int i = 0; i < tools.length(); i++) {
            JSONObject t = tools.optJSONObject(i);
            if (t == null) continue;
            JSONObject fn = t.optJSONObject("function");
            if (fn == null) continue;
            String name = fn.optString("name", "");
            if ("recall_memory".equals(name)) hasRecall = true;
            if ("remember_memory".equals(name)) hasRemember = true;
        }

        JSONArray result = new JSONArray();
        for (int i = 0; i < tools.length(); i++) result.put(tools.get(i));

        if (!hasRecall) {
            result.put(buildRecallMemoryTool());
            Log.info(LogSubsystem.MSG, "auto-injected tool: recall_memory (anthropic)");
        }
        if (!hasRemember && cfg.allowLlmMemoryWrite) {
            result.put(buildRememberMemoryTool());
            Log.info(LogSubsystem.MSG, "auto-injected tool: remember_memory (anthropic)");
        }
        return result;
    }

    private static JSONObject buildRecallMemoryTool() {
        JSONObject tool = new JSONObject();
        tool.put("type", "function");

        JSONObject fn = new JSONObject();
        fn.put("name", "recall_memory");
        fn.put("description",
                "Retrieve entries from long-term memory (SQLite + embeddings). "
                        + "Use mode=\"key\" for exact key lookup, mode=\"search\" for semantic search.");

        JSONObject params = new JSONObject();
        params.put("type", "object");

        JSONObject props = new JSONObject();
        JSONObject mode = new JSONObject();
        mode.put("type", "string");
        JSONArray modeEnum = new JSONArray();
        modeEnum.put("key");
        modeEnum.put("search");
        mode.put("enum", modeEnum);
        mode.put("description", "key — exact match on key; search — semantic top-K search");
        props.put("mode", mode);

        JSONObject query = new JSONObject();
        query.put("type", "string");
        query.put("description", "Key name (mode=key) or free-text query (mode=search)");
        props.put("query", query);

        params.put("properties", props);

        JSONArray required = new JSONArray();
        required.put("mode");
        required.put("query");
        params.put("required", required);

        fn.put("parameters", params);
        tool.put("function", fn);
        return tool;
    }

    private static JSONObject buildRememberMemoryTool() {
        JSONObject tool = new JSONObject();
        tool.put("type", "function");

        JSONObject fn = new JSONObject();
        fn.put("name", "remember_memory");
        fn.put("description",
                "Persist a key→value entry in long-term memory. "
                        + "Categories: \"text\" (default), \"command\", \"db_connection\", …");

        JSONObject params = new JSONObject();
        params.put("type", "object");

        JSONObject props = new JSONObject();
        JSONObject key = new JSONObject();
        key.put("type", "string");
        key.put("description", "Unique key");
        props.put("key", key);

        JSONObject value = new JSONObject();
        value.put("type", "string");
        value.put("description", "Value to store");
        props.put("value", value);

        JSONObject category = new JSONObject();
        category.put("type", "string");
        category.put("description", "Optional category tag");
        props.put("category", category);

        params.put("properties", props);

        JSONArray required = new JSONArray();
        required.put("key");
        required.put("value");
        params.put("required", required);

        fn.put("parameters", params);
        tool.put("function", fn);
        return tool;
    }

    private static void replaceLastUserContent(JSONObject req, String newContent) {
        JSONArray messages = req.optJSONArray("messages");
        if (messages == null) return;
        for (int i = messages.length() - 1; i >= 0; i--) {
            JSONObject m = messages.optJSONObject(i);
            if (m == null) continue;
            if (!"user".equals(m.optString("role", ""))) continue;

            Object content = m.opt("content");
            if (content instanceof JSONArray parts) {
                for (int j = 0; j < parts.length(); j++) {
                    JSONObject p = parts.optJSONObject(j);
                    if (p != null && "text".equals(p.optString("type", ""))) {
                        p.put("text", newContent);
                        return;
                    }
                }
                JSONObject head = new JSONObject();
                head.put("type", "text");
                head.put("text", newContent);
                parts.put(0, head);
            } else {
                m.put("content", newContent);
            }
            return;
        }
    }

    private static String stripSizeSuffix(String model) {
        if (model == null) return null;
        return model.replaceAll("\\s*\\([\\d.]+\\s*[GMKT]B\\)$", "").trim();
    }

    private static ResolvedModel resolveRequestedModel(JSONObject req) {
        String requestedRaw = req.optString("model", "").trim();
        String active = RuntimeState.getActiveModel();

        if (requestedRaw.isEmpty()) {
            return new ResolvedModel(active, active);
        }

        String requestedClean = stripSizeSuffix(requestedRaw);

        List<OllamaClient.ModelInfo> installed = getCachedModels();

        for (OllamaClient.ModelInfo info : installed) {
            if (info.name.equals(requestedClean)) {
                if (!requestedClean.equals(active)) {
                    RuntimeState.setActiveModel(requestedClean);
                    Log.info(LogSubsystem.MSG, "model from request: " + active + " → " + requestedClean);
                }
                return new ResolvedModel(requestedRaw, requestedClean);
            }
        }

        String autoAlias = findAutoAlias(requestedClean, installed);
        if (autoAlias != null) {
            RuntimeState.setActiveModel(autoAlias);
            Log.info(LogSubsystem.MSG, "auto-alias: " + requestedClean + " → " + autoAlias);
            return new ResolvedModel(requestedRaw, autoAlias);
        }

        Log.warn(LogSubsystem.MSG, "model not installed and no auto-alias found: requested=" + requestedClean
                + " — falling back to active=" + active);
        return new ResolvedModel(requestedRaw, active);
    }

    private static String findAutoAlias(String requested, List<OllamaClient.ModelInfo> installed) {
        if (installed.isEmpty()) return null;
        String lower = requested.toLowerCase(Locale.ROOT);

        List<OllamaClient.ModelInfo> chatModels = new ArrayList<>();
        for (OllamaClient.ModelInfo info : installed) {
            if (!info.isEmbedding) chatModels.add(info);
        }
        if (chatModels.isEmpty()) return null;

        if (lower.contains("coder") || lower.contains("code")) {
            for (OllamaClient.ModelInfo info : chatModels) {
                String n = info.name.toLowerCase(Locale.ROOT);
                if (n.contains("coder") || n.contains("code")) return info.name;
            }
        }

        if (lower.contains("flash") || lower.contains("lite") || lower.contains("mini") || lower.contains("fast")) {
            OllamaClient.ModelInfo smallest = null;
            for (OllamaClient.ModelInfo info : chatModels) {
                if (smallest == null || info.sizeBytes < smallest.sizeBytes) smallest = info;
            }
            if (smallest != null) return smallest.name;
        }

        if (lower.contains("pro") || lower.contains("max") || lower.contains("large") || lower.contains("heavy")) {
            OllamaClient.ModelInfo largest = null;
            for (OllamaClient.ModelInfo info : chatModels) {
                if (largest == null || info.sizeBytes > largest.sizeBytes) largest = info;
            }
            if (largest != null) return largest.name;
        }

        if (lower.contains("r1") || lower.contains("reason") || lower.contains("think")) {
            for (OllamaClient.ModelInfo info : chatModels) {
                String n = info.name.toLowerCase(Locale.ROOT);
                if (n.contains("r1") || n.contains("reason")) return info.name;
            }
        }

        if (lower.contains("vl") || lower.contains("vision") || lower.contains("image")) {
            for (OllamaClient.ModelInfo info : chatModels) {
                String n = info.name.toLowerCase(Locale.ROOT);
                if (n.contains("vl") || n.contains("vision") || n.contains("llava") || n.contains("moondream")) return info.name;
            }
        }

        if (lower.contains("gpt") || lower.contains("oss")) {
            for (OllamaClient.ModelInfo info : chatModels) {
                String n = info.name.toLowerCase(Locale.ROOT);
                if (n.contains("gpt") || n.contains("oss")) return info.name;
            }
        }

        return null;
    }

    private static List<OllamaClient.ModelInfo> getCachedModels() {
        long now = System.currentTimeMillis();
        if (now >= modelCacheExpiresAt) {
            modelCache = OllamaClient.getModelsInfo();
            modelCacheExpiresAt = now + MODEL_CACHE_TTL_MS;
        }
        return modelCache;
    }

    private static boolean isEmbeddingModel(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        if (lower.contains("embed") || lower.contains("bert")) return true;
        return name.equals(RuntimeState.getActiveModel()) && RuntimeState.isEmbeddingMode();
    }

    private static void handleEmbedding(HttpExchange ex, ResolvedModel model, String text) throws IOException {
        Log.info(LogSubsystem.EMBED, "Generating vector for text length=" + text.length()
                + " using model=" + model.resolved());

        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);

        OutputStream os = ex.getResponseBody();
        SseWriter sse = new SseWriter(os);

        try {
            sse.startMessage(model.requested());

            try {
                JSONArray vector = OllamaClient.embed(model.resolved(), text);
                StringBuilder sb = new StringBuilder();
                sb.append("```json\n[\n");
                int len = vector.length();
                for (int i = 0; i < len; i++) {
                    sb.append("  ").append(String.format(Locale.ROOT, "%.6f", vector.getDouble(i)));
                    if (i < len - 1) sb.append(",");
                    sb.append("\n");
                }
                sb.append("]\n```");
                sse.textDelta(sb.toString());
            } catch (Exception e) {
                sse.textDelta("❌ Embedding failed: " + e.getMessage());
            }

            sse.finish("end_turn");
        } catch (Exception e) {
            sse.fail("Embedding error: " + e.getMessage());
        }
    }

    private static String getLastUserText(JSONObject req) {
        JSONArray messages = req.optJSONArray("messages");
        if (messages == null) return null;
        for (int i = messages.length() - 1; i >= 0; i--) {
            JSONObject m = messages.optJSONObject(i);
            if (m == null) continue;
            if ("user".equals(m.optString("role", ""))) {
                Object content = m.opt("content");
                if (content instanceof String s) return s;
                if (content instanceof JSONArray parts) {
                    StringBuilder sb = new StringBuilder();
                    for (int j = 0; j < parts.length(); j++) {
                        JSONObject p = parts.optJSONObject(j);
                        if (p != null && "text".equals(p.optString("type", ""))) {
                            sb.append(p.optString("text", ""));
                        }
                    }
                    return sb.toString();
                }
                return null;
            }
        }
        return null;
    }

    private static List<String> extractUrlsFromText(String text) {
        List<String> urls = new ArrayList<>();
        if (text == null || text.isEmpty()) return urls;

        Pattern p1 = Pattern.compile("!\\[.*?\\]\\((https?://[^\\)]+)\\)");
        Matcher m1 = p1.matcher(text);
        while (m1.find()) {
            urls.add(m1.group(1));
        }

        if (text.trim().toLowerCase().startsWith("url:")) {
            String u = text.trim().substring(4).trim();
            if (u.startsWith("http")) urls.add(u);
        }
        return urls;
    }

    private static final class ParsedInput {
        JSONArray ollamaMessages = new JSONArray();
        int historyCount = 0;
        int omittedCount = 0;
        int inlineDocCount = 0;
    }

    private static final class InvalidRequest extends Exception {
        InvalidRequest(String msg) { super(msg); }
    }

    private static ParsedInput parseInput(JSONObject req, boolean isToolMode) throws InvalidRequest {
        ParsedInput out = new ParsedInput();

        JSONArray messages = req.optJSONArray("messages");
        if (messages == null) throw new InvalidRequest("missing 'messages'");

        String systemText = isToolMode
                ? HermesPrompt.withToolMode(req.optString("system", "").trim())
                : AnthropicPrompt.fetchProtocol(req.optString("system", "").trim());

        String latestReminder = req.optString("latest_reminder", "").trim();

        List<JSONObject> history = new ArrayList<>();
        for (int i = 0; i < messages.length(); i++) {
            JSONObject m = messages.optJSONObject(i);
            if (m == null) continue;
            String role = m.optString("role", "");
            if ("latest_reminder".equals(role)) {
                String c = m.optString("content", "");
                if (!c.isEmpty()) latestReminder = c;
                continue;
            }
            if (!"user".equals(role) && !"assistant".equals(role)) continue;
            history.add(m);
        }
        if (history.isEmpty()) throw new InvalidRequest("no user message in 'messages'");

        out.historyCount = history.size();

        int lastUserIdx = -1;
        for (int i = history.size() - 1; i >= 0; i--) {
            if ("user".equals(history.get(i).optString("role", ""))) {
                lastUserIdx = i;
                break;
            }
        }
        if (lastUserIdx < 0) throw new InvalidRequest("no user message in 'messages'");

        int startIdx = computeWindowStart(history);
        out.omittedCount = startIdx;

        StringBuilder systemFull = new StringBuilder();
        if (!systemText.isEmpty()) systemFull.append(systemText);
        if (startIdx > 0) {
            if (systemFull.length() > 0) systemFull.append("\n\n");
            systemFull.append("[earlier history omitted, ")
                    .append(startIdx)
                    .append(" message")
                    .append(startIdx == 1 ? "" : "s")
                    .append("]");
        }
        if (!latestReminder.isEmpty()) {
            if (systemFull.length() > 0) systemFull.append("\n\n");
            systemFull.append("[context: ").append(latestReminder).append("]");
        }
        if (systemFull.length() > 0) {
            out.ollamaMessages.put(new JSONObject()
                    .put("role", "system")
                    .put("content", systemFull.toString()));
        }

        for (int i = startIdx; i < history.size(); i++) {
            JSONObject m = history.get(i);
            String role = m.optString("role", "");
            boolean isLastUser = (i == lastUserIdx);

            if ("user".equals(role)) {
                String text = extractUserText(m);
                if (text.isEmpty() && !isLastUser) {
                    text = "[no text]";
                }

                List<String> fileNames = extractFileNames(m, isLastUser);
                if (!fileNames.isEmpty() && !isLastUser) {
                    StringBuilder filesLine = new StringBuilder();
                    for (String fn : fileNames) {
                        if (filesLine.length() > 0) filesLine.append(", ");
                        filesLine.append(fn);
                    }
                    text = text.isEmpty()
                            ? "[attached file: " + filesLine + "]"
                            : text + "\n[attached file: " + filesLine + "]";
                }

                if (isLastUser) {
                    List<String> docs = collectDocumentsText(m);
                    for (String doc : docs) {
                        if (text.length() > 0) text += "\n\n";
                        text += doc;
                    }
                }

                if (text.length() > (isLastUser ? MAX_USER_CHARS_WITH_FILES : MAX_USER_CHARS)) {
                    text = text.substring(0, (isLastUser ? MAX_USER_CHARS_WITH_FILES : MAX_USER_CHARS)) + "… [truncated]";
                }

                JSONObject um = new JSONObject();
                um.put("role", "user");
                um.put("content", text);

                JSONArray images = collectImages(m);
                List<String> urls = extractUrlsFromText(text);
                for (String u : urls) {
                    UrlFetcher.Result res = UrlFetcher.fetch(u);
                    if (res.base64Image != null) {
                        images.put(res.base64Image);
                    }
                }

                if (images.length() > 0) um.put("images", images);

                out.ollamaMessages.put(um);

            } else {
                String text = extractAssistantText(m);
                if (text.isEmpty()) text = "[no text]";
                if (text.length() > MAX_ASSISTANT_CHARS) {
                    text = text.substring(0, MAX_ASSISTANT_CHARS) + "… [truncated]";
                }
                out.ollamaMessages.put(new JSONObject()
                        .put("role", "assistant")
                        .put("content", text));
            }
        }

        return out;
    }

    private static int computeWindowStart(List<JSONObject> history) {
        if (history.isEmpty()) return 0;
        int budget = MAX_PROMPT_CHARS;
        int startIdx = history.size();
        int kept = 0;
        for (int i = history.size() - 1; i >= 0; i--) {
            int cost = costOf(history.get(i));
            if (kept >= MIN_KEEP_MESSAGES && budget - cost < 0) break;
            budget -= cost;
            startIdx = i;
            kept++;
        }
        return startIdx;
    }

    private static int costOf(JSONObject m) {
        String role = m.optString("role", "");
        String text = "user".equals(role) ? extractUserText(m) : extractAssistantText(m);
        int limit = "user".equals(role) ? MAX_USER_CHARS : MAX_ASSISTANT_CHARS;
        if (text.length() > limit) text = text.substring(0, limit);
        return text.length() + 10;
    }

    private static String extractUserText(JSONObject userMsg) {
        Object content = userMsg.opt("content");
        if (content instanceof String s) return s;
        if (content instanceof JSONArray parts) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                JSONObject p = parts.optJSONObject(i);
                if (p != null && "text".equals(p.optString("type", ""))) {
                    String t = p.optString("text", "");
                    if (!t.isEmpty()) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(t);
                    }
                }
            }
            return sb.toString();
        }
        return "";
    }

    private static String extractAssistantText(JSONObject assistantMsg) {
        Object content = assistantMsg.opt("content");
        if (content instanceof String s) return s;
        if (content instanceof JSONArray parts) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                JSONObject p = parts.optJSONObject(i);
                if (p != null && "text".equals(p.optString("type", ""))) {
                    String t = p.optString("text", "");
                    if (!t.isEmpty()) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(t);
                    }
                }
            }
            return sb.toString();
        }
        return "";
    }

    private static List<String> extractFileNames(JSONObject userMsg, boolean strict) throws InvalidRequest {
        List<String> names = new ArrayList<>();
        Object content = userMsg.opt("content");
        if (!(content instanceof JSONArray parts)) return names;

        for (int i = 0; i < parts.length(); i++) {
            JSONObject p = parts.optJSONObject(i);
            if (p == null) continue;
            String type = p.optString("type", "");
            if (!"image".equals(type) && !"document".equals(type)) continue;

            JSONObject src = p.optJSONObject("source");
            if (src == null || !"file".equals(src.optString("type", ""))) continue;
            String fileId = src.optString("file_id", "");
            if (fileId.isEmpty()) continue;

            FileRegistry.FileData f = FileRegistry.get(fileId);
            if (f == null) {
                if (strict) throw new InvalidRequest("invalid file_id: " + fileId);
                continue;
            }
            names.add(f.name);
        }
        return names;
    }

    private static JSONArray collectImages(JSONObject userMsg) throws InvalidRequest {
        JSONArray images = new JSONArray();
        Object content = userMsg.opt("content");
        if (!(content instanceof JSONArray parts)) return images;

        for (int i = 0; i < parts.length(); i++) {
            JSONObject p = parts.optJSONObject(i);
            if (p == null) continue;
            if (!"image".equals(p.optString("type", ""))) continue;

            JSONObject src = p.optJSONObject("source");
            if (src == null || !"file".equals(src.optString("type", ""))) continue;
            String fileId = src.optString("file_id", "");
            if (fileId.isEmpty()) continue;

            FileRegistry.FileData f = FileRegistry.get(fileId);
            if (f == null) throw new InvalidRequest("invalid file_id: " + fileId);
            images.put(f.dataBase64);
        }
        return images;
    }

    private static List<String> collectDocumentsText(JSONObject userMsg) throws InvalidRequest {
        List<String> out = new ArrayList<>();
        Object content = userMsg.opt("content");
        if (!(content instanceof JSONArray parts)) return out;

        Set<String> inlineExt = AppConfig.current().inlineExtensions;
        boolean allowAll = inlineExt != null && inlineExt.contains("*");

        for (int i = 0; i < parts.length(); i++) {
            JSONObject p = parts.optJSONObject(i);
            if (p == null) continue;
            if (!"document".equals(p.optString("type", ""))) continue;

            JSONObject src = p.optJSONObject("source");
            if (src == null || !"file".equals(src.optString("type", ""))) continue;
            String fileId = src.optString("file_id", "");
            if (fileId.isEmpty()) continue;

            FileRegistry.FileData f = FileRegistry.get(fileId);
            if (f == null) throw new InvalidRequest("invalid file_id: " + fileId);

            if (!allowAll && !isInlineExt(f.name, inlineExt)) {
                out.add("[attached file: " + f.name + " — binary/unsupported, contents not transmitted]");
                continue;
            }

            try {
                byte[] bytes = Base64.getDecoder().decode(f.dataBase64);
                String text = new String(bytes, StandardCharsets.UTF_8);
                if (text.length() > MAX_INLINE_FILE_CHARS) {
                    text = text.substring(0, MAX_INLINE_FILE_CHARS) + "\n… [file truncated]";
                }
                out.add("[file: " + f.name + "]\n" + text + "\n[/file: " + f.name + "]");
            } catch (Exception e) {
                out.add("[file: " + f.name + " — decode failed: " + e.getMessage() + "]");
            }
        }
        return out;
    }

    private static boolean isInlineExt(String name, Set<String> inlineExt) {
        if (name == null || inlineExt == null || inlineExt.isEmpty()) return false;
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return false;
        return inlineExt.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }
}