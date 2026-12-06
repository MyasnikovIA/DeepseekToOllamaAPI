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

import java.io.IOException;
import java.io.OutputStream;

/**
 * Anthropic Messages API handler: POST /anthropic/v1/messages.
 *
 * Единственная точка входа. Всю тяжёлую работу делегирует вспомогательным
 * классам (см. пакет ru.miacomsoft.api.anthropic):
 *
 *   - AnthropicModelResolver      — выбор модели, автоалиасы, кэш /api/tags;
 *   - AnthropicTools              — sanitize(tools[]), автоинжект query_database;
 *   - AnthropicInputParser        — парсинг messages[] → ollamaMessages[];
 *   - AnthropicEmbeddingHandler   — ответ в режиме embeddings.
 *
 * Память (recall_memory / remember_memory) — через MemoryTools.maybeInject().
 * Fetch-директивы ([FETCH] read:/sql:/recall:/…) — через FetchOrchestrator
 * и AnthropicDirectiveExtractor.
 */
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
        } catch (Exception e) {
            Http.writeError(ex, 400, "invalid json: " + e.getMessage());
            return;
        }

        String lastUserText = AnthropicInputParser.getLastUserText(req);

        AnthropicModelResolver.ResolvedModel model = AnthropicModelResolver.resolve(req);

        // Санитизация tools[] + автоинжект query_database и memory-tools.
        JSONArray tools = AnthropicTools.sanitize(req.optJSONArray("tools"));
        tools = AnthropicTools.maybeInjectDbTool(tools);
        tools = MemoryTools.maybeInject(tools, "anthropic");
        boolean isToolMode = tools != null && tools.length() > 0;

        boolean visiblePath = lastUserText != null && CommandRouter.isVisibleExpander(lastUserText);

        // Инплейс-экспансия контекста (read:/readdir:/show:/…): только для невидимых
        // экспандеров, чтобы дальше по пайплайну ушёл уже обогащённый текст.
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

        // Прямые команды (model:, sh:, db:, memory:, help: …) — до LLM не доходят.
        if (!visiblePath && lastUserText != null && CommandRouter.tryExecute(ex, lastUserText)) {
            return;
        }

        // Режим embeddings — отдельный путь: возвращаем вектор, а не текст.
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

        // Видимые экспандеры (show:/grep:/exec:): стримим их вывод прямо в SSE,
        // затем пересобираем сообщения из уже обновлённого req.
        if (visiblePath) {
            sse.startMessage(model.requested());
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
}