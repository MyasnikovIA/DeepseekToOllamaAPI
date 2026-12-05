package ru.miacomsoft.api;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.commands.CommandRouter;

import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * POST /v1/chat/completions  (OpenAI-совместимый)
 *
 * В отличие от предыдущей версии, весь стриминг теперь идёт через SseWriter
 * в OpenAI-режиме (setOpenAIMode(true)). Это позволяет переиспользовать
 * FetchOrchestrator без дублирования логики "ответ → fetch → уточнение".
 */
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

        // ---------- 1) КОНТЕКСТ-ЭКСПАНДЕРЫ ----------
        if (lastUserText != null) {
            try {
                String expanded = CommandRouter.tryExpandContext(lastUserText);
                if (expanded != null) {
                    int nl = lastUserText.indexOf('\n');
                    String query = nl < 0 ? "" : lastUserText.substring(nl + 1).trim();

                    String newContent = query.isEmpty()
                            ? expanded
                            : expanded + "\n\n" + query;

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

        // ---------- 2) ТЕРМИНАЛЬНЫЕ КОМАНДЫ ----------
        if (lastUserText != null) {
            SseWriter.setOpenAIMode(true);
            try {
                if (CommandRouter.tryExecute(ex, lastUserText)) {
                    return;
                }
            } finally {
                SseWriter.clearOpenAIMode();
            }
        }

        // ---------- 3) МОДЕЛЬ ----------
        ResolvedModel model = resolveRequestedModel(req);

        boolean think = AppConfig.current().think && req.optBoolean("think", false);

        // ---------- 4) СБОРКА messages для Ollama ----------
        JSONArray ollamaMessages = new JSONArray();

        // Инъекция [FETCH-PROTOCOL] в system, если allow_llm_fetch=true.
        // Если у клиента есть system-сообщение, модифицируем именно его.
        boolean systemHandled = false;
        JSONArray src = req.optJSONArray("messages");
        if (src != null) {
            for (int i = 0; i < src.length(); i++) {
                JSONObject m = src.optJSONObject(i);
                if (m == null) continue;
                String role = m.optString("role", "user");
                String content = m.optString("content", "");

                if ("system".equals(role) && !systemHandled) {
                    String injected = SystemPrompt.withFetchProtocol(content);
                    ollamaMessages.put(new JSONObject()
                            .put("role", "system")
                            .put("content", injected));
                    systemHandled = true;
                } else {
                    ollamaMessages.put(new JSONObject()
                            .put("role", role)
                            .put("content", content));
                }
            }
        }
        if (!systemHandled) {
            String injected = SystemPrompt.withFetchProtocol("");
            if (!injected.isEmpty()) {
                JSONArray withSystem = new JSONArray();
                withSystem.put(new JSONObject()
                        .put("role", "system")
                        .put("content", injected));
                for (int i = 0; i < ollamaMessages.length(); i++) {
                    withSystem.put(ollamaMessages.get(i));
                }
                ollamaMessages = withSystem;
            }
        }

        Log.info(LogSubsystem.MSG, "OpenAI req: out ollama messages=" + ollamaMessages.length()
                + ", think=" + think + ", model=" + model.resolved());

        // ---------- 5) SSE-ответ через оркестратор ----------
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);
        OutputStream os = ex.getResponseBody();

        SseWriter sse = new SseWriter(os);
        SseWriter.setOpenAIMode(true);
        try {
            FetchOrchestrator.Result res = FetchOrchestrator.run(
                    ollamaMessages,
                    model.resolved(),
                    model.requested(),
                    think,
                    sse,
                    sse::isClosed);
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
    //  Подмена последнего user-сообщения
    // ============================================================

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

    // ============================================================
    //  resolveRequestedModel / findAutoAlias / getCachedModels / getLastUserText
    //  (без изменений)
    // ============================================================

    private static ResolvedModel resolveRequestedModel(JSONObject req) {
        String requested = req.optString("model", "").trim();
        String active = RuntimeState.getActiveModel();

        if (requested.isEmpty()) {
            return new ResolvedModel(active, active);
        }

        List<OllamaClient.ModelInfo> installed = getCachedModels();

        for (OllamaClient.ModelInfo info : installed) {
            if (info.name.equals(requested)) {
                if (!requested.equals(active)) {
                    RuntimeState.setActiveModel(requested);
                }
                return new ResolvedModel(requested, requested);
            }
        }

        String autoAlias = findAutoAlias(requested, installed);
        if (autoAlias != null) {
            RuntimeState.setActiveModel(autoAlias);
            Log.info(LogSubsystem.MSG, "auto-alias: " + requested + " → " + autoAlias);
            return new ResolvedModel(requested, autoAlias);
        }

        Log.warn(LogSubsystem.MSG, "model not installed and no auto-alias found: requested=" + requested
                + " — falling back to active=" + active);
        return new ResolvedModel(requested, active);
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