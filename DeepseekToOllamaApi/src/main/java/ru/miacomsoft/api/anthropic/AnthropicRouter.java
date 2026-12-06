package ru.miacomsoft.api.anthropic;

import com.sun.net.httpserver.HttpServer;

/**
 * Регистрация эндпоинтов Anthropic API.
 *
 * Отдельный роутер от Hermes (OpenAI-совместимого) — чтобы каждый протокол
 * можно было развивать независимо.
 */
public final class AnthropicRouter {

    private AnthropicRouter() {}

    public static void register(HttpServer server) {
        // Список моделей в Anthropic-формате (data, has_more, first_id, last_id).
        server.createContext("/anthropic/v1/models", AnthropicModelListHandler::handle);

        // Anthropic API: файлы и сообщения.
        server.createContext("/anthropic/v1/files",    AnthropicFilesHandler::handle);
        server.createContext("/anthropic/v1/messages", AnthropicMessagesHandler::handle);
    }
}