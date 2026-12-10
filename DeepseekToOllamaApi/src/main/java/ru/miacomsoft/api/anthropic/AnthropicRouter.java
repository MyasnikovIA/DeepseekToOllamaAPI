package ru.miacomsoft.api.anthropic;

import com.sun.net.httpserver.HttpServer;

/**
 * Регистрация эндпоинтов Anthropic API.
 */
public final class AnthropicRouter {

    private AnthropicRouter() {}

    public static void register(HttpServer server) {
        // === СТАНДАРТНЫЕ ПУТИ ANTHROPIC API ===
        // Внимание: /v1/models обрабатывается в Main.java (там общий диспетчер)
        server.createContext("/v1/files",    AnthropicFilesHandler::handle);
        server.createContext("/v1/messages", AnthropicMessagesHandler::handle);

        // === ПУТИ С ПРЕФИКСОМ /anthropic ===
        server.createContext("/anthropic/v1/models", AnthropicModelListHandler::handle);
        server.createContext("/anthropic/v1/files",    AnthropicFilesHandler::handle);
        server.createContext("/anthropic/v1/messages", AnthropicMessagesHandler::handle);
    }
}