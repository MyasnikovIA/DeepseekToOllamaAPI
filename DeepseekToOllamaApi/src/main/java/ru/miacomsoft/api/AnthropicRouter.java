package ru.miacomsoft.api;

import com.sun.net.httpserver.HttpServer;

/**
 * Регистрация всех эндпоинтов (Anthropic и OpenAI) на HttpServer.
 */
public final class AnthropicRouter {

    private AnthropicRouter() {}

    public static void register(HttpServer server) {
        // 1. Списки моделей
        server.createContext("/models",             AnthropicModelsHandler::handle);
        server.createContext("/v1/models",          AnthropicModelsHandler::handle);
        server.createContext("/anthropic/v1/models", AnthropicModelListHandler::handle);

        // 2. Anthropic API (старый режим)
        server.createContext("/anthropic/v1/files",    AnthropicFilesHandler::handle);
        server.createContext("/anthropic/v1/messages", AnthropicMessagesHandler::handle);

        // 3. OpenAI API (новый режим Hermes llm-pi-ai)
        server.createContext("/v1/chat/completions", OpenAIChatHandler::handle);
        server.createContext("/chat/completions",    OpenAIChatHandler::handle);
    }
}