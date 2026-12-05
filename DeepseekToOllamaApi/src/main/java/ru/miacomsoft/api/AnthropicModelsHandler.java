package ru.miacomsoft.api;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;

/**
 * GET /models
 *
 * Возвращает активную модель, которая сейчас установлена в RuntimeState.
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
        // Читаем активную модель из RuntimeState, а не из конфига
        model.put("id", RuntimeState.getActiveModel());
        model.put("object", "model");
        model.put("created", 0L);
        model.put("owned_by", "miacomsoft-proxy");

        JSONObject resp = new JSONObject();
        resp.put("object", "list");
        resp.put("data", new JSONArray().put(model));

        Http.writeJson(ex, 200, resp);
    }
}