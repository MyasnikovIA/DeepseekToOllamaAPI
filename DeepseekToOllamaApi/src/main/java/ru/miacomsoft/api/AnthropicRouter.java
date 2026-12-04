package ru.miacomsoft.api;

import com.sun.net.httpserver.HttpServer;

/**
 * Регистрация всех Anthropic-совместимых эндпоинтов на HttpServer (порт 8082).
 *
 *   GET    /models                   — verifyApiKey в проекте 1
 *   POST   /anthropic/v1/files       — uploadFile
 *   DELETE /anthropic/v1/files/{id}  — deleteFile
 *   POST   /anthropic/v1/messages    — streamMessage (SSE)
 *
 * HttpServer матчит контексты по самому длинному префиксу, поэтому
 * "/anthropic/v1/files" и "/anthropic/v1/files/{id}" живут под одним
 * контекстом — разделение по HTTP-методу и по path внутри
 * AnthropicFilesHandler.
 */
public final class AnthropicRouter {

    private AnthropicRouter() {}

    public static void register(HttpServer server) {
        server.createContext("/models",                AnthropicModelsHandler::handle);
        server.createContext("/anthropic/v1/files",    AnthropicFilesHandler::handle);
        server.createContext("/anthropic/v1/messages", AnthropicMessagesHandler::handle);
    }
}