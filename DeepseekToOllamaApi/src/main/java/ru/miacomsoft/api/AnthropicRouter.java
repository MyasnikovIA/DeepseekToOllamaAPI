package ru.miacomsoft.api;

import com.sun.net.httpserver.HttpServer;

/**
 * Регистрация всех Anthropic-совместимых и OpenAI-совместимых эндпоинтов
 * на HttpServer (по умолчанию порт 8082).
 *
 *   GET    /models                   — все модели Ollama (OpenAI-формат)
 *   GET    /v1/models                — то же (для OpenAI-клиентов)
 *   GET    /anthropic/v1/models      — все модели Ollama (Anthropic-формат, для deepseek-harness)
 *   POST   /anthropic/v1/files       — uploadFile
 *   DELETE /anthropic/v1/files/{id}  — deleteFile
 *   POST   /anthropic/v1/messages    — streamMessage (SSE, Anthropic Messages API)
 *
 * HttpServer матчит контексты по самому длинному префиксу, поэтому
 * "/anthropic/v1/files" и "/anthropic/v1/files/{id}" живут под одним
 * контекстом — разделение по HTTP-методу и по path внутри
 * AnthropicFilesHandler.
 */
public final class AnthropicRouter {

    private AnthropicRouter() {}

    public static void register(HttpServer server) {
        // Список моделей — три пути под разные клиенты
        server.createContext("/models",             AnthropicModelsHandler::handle);
        server.createContext("/v1/models",          AnthropicModelsHandler::handle);
        server.createContext("/anthropic/v1/models", AnthropicModelListHandler::handle);

        // Файлы и сообщения — Anthropic-совместимые
        server.createContext("/anthropic/v1/files",    AnthropicFilesHandler::handle);
        server.createContext("/anthropic/v1/messages", AnthropicMessagesHandler::handle);
    }
}