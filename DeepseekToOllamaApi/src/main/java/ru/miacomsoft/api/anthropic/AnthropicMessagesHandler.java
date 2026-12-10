package ru.miacomsoft.api.anthropic;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.core.FetchOrchestrator;
import ru.miacomsoft.api.memory.MemoryTools;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;
import ru.miacomsoft.api.utils.SseWriter;
import ru.miacomsoft.api.commands.CommandRouter;
import ru.miacomsoft.api.commands.ContextExpander;

import java.io.IOException;
import java.io.OutputStream;

public final class AnthropicMessagesHandler {

    private static final long MAX_BODY_BYTES = 10L * 1024 * 1024;

    private AnthropicMessagesHandler() {}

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
                System.out.println("\n================ [DEBUG] INCOMING CLIENT REQUEST ================");
                System.out.println(req.toString(2)); // Вывод с отступами в 2 пробела
                System.out.println("=================================================================\n");
            }

        } catch (Exception e) {
            Http.writeError(ex, 400, "invalid json: " + e.getMessage());
            return;
        }

        // === temperature: клиент может присылать в теле запроса; иначе — из config ===
        double temperature = req.optDouble("temperature", AppConfig.current().temperature);
        if (Double.isNaN(temperature) || temperature < 0.0 || temperature > 2.0) {
            temperature = AppConfig.current().temperature;
        }

        String lastUserText = AnthropicInputParser.getLastUserText(req);
        boolean visiblePath = lastUserText != null && CommandRouter.isVisibleExpander(lastUserText);

        // === 1. ПЕРЕХВАТ ОБЫЧНЫХ КОМАНД ===
        if (!visiblePath && lastUserText != null) {
            if (CommandRouter.tryExecute(ex, lastUserText)) {
                return;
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
                sse.startMessage(resolveDisplayModel(req));
                try {
                    String expanded = CommandRouter.tryExpandContext(lastUserText, false, null);
                    if (expanded != null) {
                        sse.textDelta(expanded);
                    }
                    sse.finish("end_turn");
                } catch (Exception e) {
                    sse.fail("context expansion failed: " + e.getMessage());
                }
                return;
            }
        }

        // === 3. РАЗРЕШЕНИЕ МОДЕЛИ + ENDPOINT ===
        AnthropicModelResolver.ResolvedModel model = AnthropicModelResolver.resolve(req);

        JSONArray tools = AnthropicTools.sanitize(req.optJSONArray("tools"));
        tools = AnthropicTools.maybeInjectDbTool(tools);
        tools = MemoryTools.maybeInject(tools, "anthropic");
        boolean isToolMode = tools != null && tools.length() > 0;

        // === 4. РАСШИРЕНИЕ КОНТЕКСТА ===
        if (!visiblePath && lastUserText != null) {
            try {
                String expanded = CommandRouter.tryExpandContext(lastUserText, false, null);
                if (expanded != null) {
                    int nl = lastUserText.indexOf('\n');
                    String query = nl < 0 ? "" : lastUserText.substring(nl + 1).trim();
                    String newContent = query.isEmpty() ? expanded : expanded + "\n\n" + query;
                    AnthropicInputParser.replaceLastUserContent(req, newContent);
                    lastUserText = newContent;
                    Log.info(LogSubsystem.MSG, "context expansion: "
                            + expanded.length() + " chars injected into last user message");
                }
            } catch (IOException e) {
                Http.writeError(ex, 400, "context expansion failed: " + e.getMessage());
                return;
            }
        }

        if (AnthropicModelResolver.isEmbeddingModel(model.resolved())
                && lastUserText != null && !lastUserText.trim().isEmpty()) {
            AnthropicEmbeddingHandler.handle(ex, model, lastUserText);
            return;
        }

        boolean clientThinking = false;
        JSONObject thinkingObj = req.optJSONObject("thinking");
        if (thinkingObj != null && "enabled".equalsIgnoreCase(thinkingObj.optString("type", ""))) {
            clientThinking = true;
        }
        boolean think = AppConfig.current().think && clientThinking;

        AnthropicInputParser.ParsedInput parsed;
        try {
            parsed = AnthropicInputParser.parse(req, isToolMode);
        } catch (AnthropicInputParser.InvalidRequest ir) {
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
                + ", temperature=" + temperature
                + ", model=" + model.endpointName() + "/" + modelLabel
                + ", endpointUrl=" + (model.endpoint() == null ? "?" : model.endpoint().url)
                + ", isToolMode=" + isToolMode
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

        if (visiblePath) {
            sse.startMessage(displayModel);
            try {
                int nl = lastUserText.indexOf('\n');
                String query = nl < 0 ? "" : lastUserText.substring(nl + 1).trim();

                String expanded = CommandRouter.tryExpandContext(lastUserText, false, sse::textDelta);

                String newContent = query.isEmpty() ? expanded : expanded + "\n\n" + query;
                AnthropicInputParser.replaceLastUserContent(req, newContent);

                parsed = AnthropicInputParser.parse(req, isToolMode);

                sse.textDelta("\n\n---\n\n");
            } catch (Exception e) {
                Log.error(LogSubsystem.MSG, "visible expander failed: " + e.getMessage());
                sse.fail("visible expander failed: " + e.getMessage());
                return;
            }
        }

        try {
            FetchOrchestrator.Result res = FetchOrchestrator.run(
                    model.endpoint(),
                    parsed.ollamaMessages,
                    tools,
                    model.resolved(),
                    displayModel,
                    think,
                    temperature,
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
}