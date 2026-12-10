package ru.miacomsoft.api.hermes;

import com.sun.net.httpserver.HttpServer;

/**
 * Регистрация эндпоинтов «Hermes llm-pi-ai» (OpenAI-совместимый API).
 */
public final class HermesRouter {

    private HermesRouter() {}

    public static void register(HttpServer server) {

        // OpenAI Chat Completions.
        server.createContext("/v1/chat/completions", OpenAIChatHandler::handle);
        server.createContext("/chat/completions",    OpenAIChatHandler::handle);
    }
}