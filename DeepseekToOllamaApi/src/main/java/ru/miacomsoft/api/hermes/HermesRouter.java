package ru.miacomsoft.api.hermes;

import com.sun.net.httpserver.HttpServer;

/**
 * Регистрация эндпоинтов «Hermes llm-pi-ai» (OpenAI-совместимый API).
 *
 * Отдельный роутер от Anthropic — чтобы каждый протокол можно было
 * развивать независимо.
 */
public final class HermesRouter {

    private HermesRouter() {}

    public static void register(HttpServer server) {
        // Списки моделей в OpenAI-формате (object=list, data[] с id/owned_by).
        server.createContext("/models",    OpenAIModelsHandler::handle);
        server.createContext("/v1/models", OpenAIModelsHandler::handle);

        // OpenAI Chat Completions.
        server.createContext("/v1/chat/completions", OpenAIChatHandler::handle);
        server.createContext("/chat/completions",    OpenAIChatHandler::handle);
    }
}