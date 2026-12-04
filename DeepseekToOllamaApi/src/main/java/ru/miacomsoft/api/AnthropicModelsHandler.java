package ru.miacomsoft.api;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;

/**
 * GET /models
 *
 * Проект 1 вызывает этот эндпоинт из verifyApiKey() при сохранении API Key.
 * Ключ не проверяем — прокси работает без аутентификации, любой ключ валиден.
 *
 * Имя модели берём из Ollama upstream: Main.resolveModelName() сначала
 * смотрит -Dollama.model=, потом GET /api/tags (первая модель), потом
 * DEFAULT_MODEL.
 */
public final class AnthropicModelsHandler {

    private AnthropicModelsHandler() {}

    public static void handle(HttpExchange ex) throws IOException {
        Http.setCors(ex);
        if ("OPTIONS".equalsIgnoreCase(ex.getRequestMethod())) {
            Http.emptyOk(ex);
            return;
        }
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            Http.writeError(ex, 405, "method not allowed");
            return;
        }

        JSONObject model = new JSONObject();
        model.put("id", Main.resolveModelName());
        model.put("object", "model");
        model.put("created", 0L);
        model.put("owned_by", "miacomsoft-proxy");

        JSONObject resp = new JSONObject();
        resp.put("object", "list");
        resp.put("data", new JSONArray().put(model));

        Http.writeJson(ex, 200, resp);
    }
}