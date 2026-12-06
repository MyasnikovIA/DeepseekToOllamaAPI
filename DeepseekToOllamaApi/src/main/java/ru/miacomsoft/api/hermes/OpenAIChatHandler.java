package ru.miacomsoft.api.hermes;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.core.FetchOrchestrator;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;
import ru.miacomsoft.api.core.OllamaClient;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.anthropic.AnthropicPrompt;
import ru.miacomsoft.api.commands.CommandRouter;
import ru.miacomsoft.api.commands.ContextExpander;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.memory.MemoryTools;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

public final class OpenAIChatHandler {

    private static final long MAX_BODY_BYTES = 10L * 1024 * 1024;
    private static final long MODEL_CACHE_TTL_MS = 5_000L;
    private static volatile long modelCacheExpiresAt = 0L;
    private static volatile List<OllamaClient.ModelInfo> modelCache = Collections.emptyList();

    private OpenAIChatHandler() {}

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
        tools = MemoryTools.maybeInject(tools, "openai");
        boolean isToolMode = tools != null && tools.length() > 0;

        boolean visiblePath = lastUserText != null && CommandRouter.isVisibleExpander(lastUserText);

        // В методе handle(), после проверки visiblePath:
        // === ПЕРЕХВАТ ТЕРМИНАЛЬНЫХ ЭКСПАНДЕРОВ (SQL) ===
        if (!visiblePath && lastUserText != null) {
            ContextExpander exp = CommandRouter.findExpanderFor(lastUserText);
            if (exp != null && exp.isTerminal(lastUserText)) {
                ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
                ex.getResponseHeaders().set("Cache-Control", "no-cache");
                ex.getResponseHeaders().set("Connection", "keep-alive");
                ex.getResponseHeaders().set("X-Accel-Buffering", "no");
                ex.sendResponseHeaders(200, 0);
                OutputStream os = ex.getResponseBody();
                SseWriter sse = new SseWriter(os);
                SseWriter.setOpenAIMode(true);
                sse.startMessage(model.requested());
                try {
                    String expanded = CommandRouter.tryExpandContext(lastUserText, false, null);
                    if (expanded != null) {
                        sse.textDelta(expanded);
                    }
                    sse.finish("end_turn");
                } catch (Exception e) {
                    sse.fail("context expansion failed: " + e.getMessage());
                } finally {
                    SseWriter.clearOpenAIMode();
                }
                return; // Завершаем запрос, LLM не вызывается
            }
        }
        // ==================================================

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

        if (!visiblePath && lastUserText != null) {
            SseWriter.setOpenAIMode(true);
            try {
                if (CommandRouter.tryExecute(ex, lastUserText)) {
                    return;
                }
            } finally {
                SseWriter.clearOpenAIMode();
            }
        }

        JSONArray ollamaMessages = new JSONArray();
        boolean systemHandled = false;
        JSONArray src = req.optJSONArray("messages");
        if (src != null) {
            for (int i = 0; i < src.length(); i++) {
                JSONObject m = src.optJSONObject(i);
                if (m == null) continue;
                String role = m.optString("role", "user");
                String content = m.optString("content", "");
                if ("system".equals(role) && !systemHandled) {
                    String injected = isToolMode
                            ? HermesPrompt.withToolMode(content)
                            : AnthropicPrompt.fetchProtocol(content);
                    ollamaMessages.put(new JSONObject().put("role", "system").put("content", injected));
                    systemHandled = true;
                } else {
                    ollamaMessages.put(new JSONObject().put("role", role).put("content", content));
                }
            }
        }
        if (!systemHandled) {
            String injected = isToolMode
                    ? HermesPrompt.withToolMode("")
                    : AnthropicPrompt.fetchProtocol("");
            if (!injected.isEmpty()) {
                JSONArray withSystem = new JSONArray();
                withSystem.put(new JSONObject().put("role", "system").put("content", injected));
                for (int i = 0; i < ollamaMessages.length(); i++) {
                    withSystem.put(ollamaMessages.get(i));
                }
                ollamaMessages = withSystem;
            }
        }

        boolean think = AppConfig.current().think && req.optBoolean("think", false);

        Log.info(LogSubsystem.MSG, "OpenAI req: out ollama messages=" + ollamaMessages.length()
                + ", tools=" + (tools == null ? 0 : tools.length())
                + ", isToolMode=" + isToolMode
                + ", think=" + think + ", model=" + model.resolved()
                + ", visiblePath=" + visiblePath);

        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);
        OutputStream os = ex.getResponseBody();

        SseWriter sse = new SseWriter(os);
        SseWriter.setOpenAIMode(true);
        try {
            if (visiblePath) {
                sse.startMessage(model.requested());
                try {
                    int nl = lastUserText.indexOf('\n');
                    String query = nl < 0 ? "" : lastUserText.substring(nl + 1).trim();

                    String expanded = CommandRouter.tryExpandContext(lastUserText, false, sse::textDelta);

                    String newContent = query.isEmpty() ? expanded : expanded + "\n\n" + query;
                    replaceLastUserContent(req, newContent);

                    JSONArray updated = new JSONArray();
                    boolean sysDone = false;
                    JSONArray src2 = req.optJSONArray("messages");
                    if (src2 != null) {
                        for (int i = 0; i < src2.length(); i++) {
                            JSONObject m = src2.optJSONObject(i);
                            if (m == null) continue;
                            String role = m.optString("role", "user");
                            String content = m.optString("content", "");
                            if ("system".equals(role) && !sysDone) {
                                String injected = isToolMode
                                        ? HermesPrompt.withToolMode(content)
                                        : AnthropicPrompt.fetchProtocol(content);
                                updated.put(new JSONObject()
                                        .put("role", "system")
                                        .put("content", injected));
                                sysDone = true;
                            } else {
                                updated.put(new JSONObject().put("role", role).put("content", content));
                            }
                        }
                    }
                    if (!sysDone) {
                        String injected = isToolMode
                                ? HermesPrompt.withToolMode("")
                                : AnthropicPrompt.fetchProtocol("");
                        if (!injected.isEmpty()) {
                            JSONArray withSys = new JSONArray();
                            withSys.put(new JSONObject().put("role", "system").put("content", injected));
                            for (int i = 0; i < updated.length(); i++) withSys.put(updated.get(i));
                            updated = withSys;
                        }
                    }
                    ollamaMessages = updated;

                    sse.textDelta("\n\n---\n\n");
                } catch (Exception e) {
                    Log.error(LogSubsystem.MSG, "visible expander failed: " + e.getMessage());
                    sse.fail("visible expander failed: " + e.getMessage());
                    return;
                }
            }

            FetchOrchestrator.Result res = FetchOrchestrator.run(
                    ollamaMessages,
                    tools,
                    model.resolved(),
                    model.requested(),
                    think,
                    sse,
                    sse::isClosed,
                    visiblePath,
                    new HermesDirectiveExtractor()
            );
            Log.info(LogSubsystem.MSG, "OpenAI orchestrator finished: completed=" + res.completed
                    + ", iterations=" + res.iterations
                    + ", error=" + (res.error == null ? "<none>" : res.error));
        } catch (Exception e) {
            Log.error(LogSubsystem.MSG, "orchestrator crashed: " + e.getMessage());
            if (!sse.isClosed()) sse.fail("orchestrator crashed: " + e.getMessage());
        } finally {
            SseWriter.clearOpenAIMode();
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

    /**
     * Если включён allow_llm_db, реестр не пуст и клиент уже работает в tool-режиме
     * (tools[] непустой), добавляем инструмент "query_database" — если клиент его
     * не прислал сам. Это позволяет LLM в Hermes-режиме использовать нативные
     * tool-calls для запросов к БД.
     *
     * Если tools == null (нет tools[] вовсе) — возвращаем null: не включаем
     * tool-режим без запроса клиента. В этом случае LLM получает [FETCH] sql:…
     * через AnthropicPrompt.fetchProtocol — это текстовый путь.
     */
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

        Log.info(LogSubsystem.MSG, "auto-injected tool: query_database");
        return result;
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
                JSONObject head = new JSONObject().put("type", "text").put("text", newContent);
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
        for (OllamaClient.ModelInfo info : installed) if (!info.isEmbedding) chatModels.add(info);
        if (chatModels.isEmpty()) return null;
        if (lower.contains("coder") || lower.contains("code")) {
            for (OllamaClient.ModelInfo info : chatModels) {
                String n = info.name.toLowerCase(Locale.ROOT);
                if (n.contains("coder") || n.contains("code")) return info.name;
            }
        }
        if (lower.contains("flash") || lower.contains("lite") || lower.contains("mini") || lower.contains("fast")) {
            OllamaClient.ModelInfo smallest = null;
            for (OllamaClient.ModelInfo info : chatModels)
                if (smallest == null || info.sizeBytes < smallest.sizeBytes) smallest = info;
            if (smallest != null) return smallest.name;
        }
        if (lower.contains("pro") || lower.contains("max") || lower.contains("large") || lower.contains("heavy")) {
            OllamaClient.ModelInfo largest = null;
            for (OllamaClient.ModelInfo info : chatModels)
                if (largest == null || info.sizeBytes > largest.sizeBytes) largest = info;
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
            }
        }
        return null;
    }
}