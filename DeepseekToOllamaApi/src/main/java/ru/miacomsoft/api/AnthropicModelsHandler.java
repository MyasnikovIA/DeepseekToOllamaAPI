package ru.miacomsoft.api;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.List;

/**
 * GET /models       — список всех моделей Ollama (OpenAI-формат)
 * GET /v1/models    — то же (для OpenAI-клиентов, ожидающих префикс /v1)
 *
 * Активная модель (RuntimeState.getActiveModel()) помечается полем
 * "active": true. Это расширение, не ломающее OpenAI-совместимость:
 * стандартные клиенты игнорируют неизвестные поля.
 *
 * Формат (OpenAI Models API):
 *   {
 *     "object": "list",
 *     "data": [
 *       {
 *         "id": "ishumilin/deepseek-r1-coder-tools:8b",
 *         "object": "model",
 *         "created": 0,
 *         "owned_by": "ollama",
 *         "active": false,
 *         "size_bytes": 5400000000
 *       }
 *     ]
 *   }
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

        String activeModel = RuntimeState.getActiveModel();
        List<OllamaClient.ModelInfo> installed = OllamaClient.getModelsInfo();

        JSONArray data = new JSONArray();

        // Если Ollama недоступна или пуста — всё равно отдаём активную модель,
        // чтобы UI не показывал «No models found», когда RuntimeState её знает.
        if (installed.isEmpty()) {
            JSONObject fallback = new JSONObject();
            fallback.put("id", activeModel);
            fallback.put("object", "model");
            fallback.put("created", 0L);
            fallback.put("owned_by", "ollama");
            fallback.put("active", true);
            data.put(fallback);
        } else {
            for (OllamaClient.ModelInfo info : installed) {
                if (info.name == null || info.name.isEmpty()) continue;
                JSONObject item = new JSONObject();
                item.put("id", info.name);
                item.put("object", "model");
                item.put("created", 0L);
                item.put("owned_by", "ollama");
                item.put("active", info.name.equals(activeModel));
                if (info.sizeBytes > 0) {
                    item.put("size_bytes", info.sizeBytes);
                }
                if (info.isEmbedding) {
                    item.put("is_embedding", true);
                }
                data.put(item);
            }
        }

        JSONObject resp = new JSONObject();
        resp.put("object", "list");
        resp.put("data", data);

        System.out.println("[MODELS] GET " + ex.getRequestURI().getPath()
                + " → " + data.length() + " model(s), active=" + activeModel);
        Http.writeJson(ex, 200, resp);
    }
}