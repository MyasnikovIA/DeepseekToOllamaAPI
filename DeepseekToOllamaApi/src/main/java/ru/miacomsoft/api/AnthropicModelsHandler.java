package ru.miacomsoft.api;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;

/**
 * GET /models
 *
 * Проект 1 вызывает этот эндпоинт из verifyApiKey() при сохранении API Key.
 * Ключ проверяется по AppConfig.current().apiKeys — если список пуст,
 * принимается любой непустой ключ (см. Auth).
 *
 * Имя модели берём из AppConfig.model (выбрана при старте: явная из
 * config.json / флаг -Dollama.model / DEFAULT_MODEL / первая из /api/tags).
 */
public final class AnthropicModelsHandler {

    private AnthropicModelsHandler() {}

    public static void handle(HttpExchange ex) throws IOException {
        Http.setCors(ex);
        if (!Http.gate(ex)) {
            return;
        }
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            Http.writeError(ex, 405, "method not allowed");
            return;
        }

        JSONObject model = new JSONObject();
        model.put("id", AppConfig.current().model);
        model.put("object", "model");
        model.put("created", 0L);
        model.put("owned_by", "miacomsoft-proxy");

        JSONObject resp = new JSONObject();
        resp.put("object", "list");
        resp.put("data", new JSONArray().put(model));

        Http.writeJson(ex, 200, resp);
    }
}