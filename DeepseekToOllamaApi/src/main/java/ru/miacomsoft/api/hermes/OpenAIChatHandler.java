package ru.miacomsoft.api.hermes;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.core.FetchOrchestrator;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;
import ru.miacomsoft.api.anthropic.AnthropicModelResolver;
import ru.miacomsoft.api.anthropic.AnthropicPrompt;
import ru.miacomsoft.api.commands.CommandRouter;
import ru.miacomsoft.api.commands.ContextExpander;
import ru.miacomsoft.api.memory.MemoryTools;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.io.OutputStream;

public final class OpenAIChatHandler {

    private static final long MAX_BODY_BYTES = 10L * 1024 * 1024;

    private OpenAIChatHandler() {}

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

            // === [DEBUG] ВХОДЯЩИЙ ЗАПРОС ОТ КЛИЕНТА ===
            if (AppConfig.current().debug) {
                System.out.println("\n================ [DEBUG] INCOMING CLIENT REQUEST (OpenAI) ================");
                System.out.println(req.toString(2));
                System.out.println("==========================================================================\n");
            }

        } catch (Exception e) {
            Http.writeError(ex, 400, "invalid json: " + e.getMessage());
            return;
        }

        // Имя модели, которое запросил клиент (ProxyAI). Нужно для корректного SSE.
        String clientModel = req.optString("model", "gpt-3.5-turbo");

        // === temperature: клиент может присылать в теле запроса; иначе — из config ===
        double temperature = req.optDouble("temperature", AppConfig.current().temperature);
        if (Double.isNaN(temperature) || temperature < 0.0 || temperature > 2.0) {
            temperature = AppConfig.current().temperature;
        }

        String lastUserText = getLastUserText(req);
        boolean visiblePath = lastUserText != null && CommandRouter.isVisibleExpander(lastUserText);

        // === 1. ПЕРЕХВАТ ОБЫЧНЫХ КОМАНД ===
        if (!visiblePath && lastUserText != null) {
            // Передаем имя модели, чтобы ProxyAI не игнорировал ответ
            SseWriter.setOpenAIMode(true, clientModel);
            try {
                if (CommandRouter.tryExecute(ex, lastUserText)) {
                    return;
                }
            } finally {
                SseWriter.clearOpenAIMode();
            }
        }

        // === 2. ПЕРЕХВАТ ТЕРМИНАЛЬНЫХ ЭКСПАНДЕРОВ ===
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
                SseWriter.setOpenAIMode(true, clientModel);
                sse.startMessage(resolveDisplayModel(req));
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
                return;
            }
        }

        // === 3. РАЗРЕШЕНИЕ МОДЕЛИ + ENDPOINT ===
        AnthropicModelResolver.ResolvedModel model = AnthropicModelResolver.resolve(req);

        JSONArray tools = sanitizeTools(req.optJSONArray("tools"));
        tools = maybeInjectDbTool(tools);
        tools = MemoryTools.maybeInject(tools, "openai");
        boolean isToolMode = tools != null && tools.length() > 0;

        // === 4. РАСШИРЕНИЕ КОНТЕКСТА ===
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
                + ", think=" + think
                + ", temperature=" + temperature
                + ", model=" + model.endpointName() + "/" + model.resolved()
                + ", endpointUrl=" + (model.endpoint() == null ? "?" : model.endpoint().url)
                + ", visiblePath=" + visiblePath);

        String displayModel = model.requested().isEmpty()
                ? model.endpointName() + "/" + model.resolved()
                : model.requested();

        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);
        OutputStream os = ex.getResponseBody();

        SseWriter sse = new SseWriter(os);
        SseWriter.setOpenAIMode(true, clientModel);
        try {
            if (visiblePath) {
                sse.startMessage(displayModel);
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
                    model.endpoint(),
                    ollamaMessages,
                    tools,
                    model.resolved(),
                    displayModel,
                    think,
                    temperature,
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

    private static String resolveDisplayModel(JSONObject req) {
        try {
            AnthropicModelResolver.ResolvedModel m = AnthropicModelResolver.resolve(req);
            return m.requested().isEmpty()
                    ? m.endpointName() + "/" + m.resolved()
                    : m.requested();
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static JSONArray sanitizeTools(JSONArray originalTools) {
        if (originalTools == null) return null;
        JSONArray clean = new JSONArray();
        for (int i = 0; i < originalTools.length(); i++) {
            JSONObject t = originalTools.optJSONObject(i);
            if (t == null) continue;
            String type = t.optString("type", "");
            if (!"function".equals(type)) continue;
            JSONObject fn = t.optJSONObject("function");
            if (fn == null) continue;
            String name = fn.optString("name", "");
            if (name.isEmpty()) continue;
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
        if (ru.miacomsoft.api.db.DbRegistry.isEmpty()) return tools;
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
        fn.put("description", "Execute a SQL query against a named database connection.");

        JSONObject params = new JSONObject();
        params.put("type", "object");
        JSONObject props = new JSONObject();
        JSONObject conn = new JSONObject().put("type", "string").put("description", "Connection name");
        props.put("connection", conn);
        JSONObject sql = new JSONObject().put("type", "string").put("description", "SQL query");
        props.put("sql", sql);
        params.put("properties", props);
        JSONArray required = new JSONArray().put("connection").put("sql");
        params.put("required", required);

        fn.put("parameters", params);
        tool.put("function", fn);

        JSONArray result = new JSONArray();
        for (int i = 0; i < tools.length(); i++) result.put(tools.get(i));
        result.put(tool);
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