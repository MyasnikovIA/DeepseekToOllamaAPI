package ru.miacomsoft.api;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.List;

/**
 * GET /anthropic/v1/models
 *
 * Возвращает список всех моделей, установленных в Ollama, в формате
 * Anthropic Models API. Используется клиентами DeepSeek Harness для
 * наполнения выпадающего списка моделей.
 *
 * Формат ответа (Anthropic Models API):
 *   {
 *     "data": [
 *       {
 *         "type": "model",
 *         "id": "ishumilin/deepseek-r1-coder-tools:8b",
 *         "display_name": "deepseek-r1-coder-tools:8b",
 *         "created_at": "2024-01-01T00:00:00Z"
 *       }
 *     ],
 *     "has_more": false,
 *     "first_id": "...",
 *     "last_id": "..."
 *   }
 *
 * Если Ollama недоступна или пуста — возвращается пустой data[] с has_more=false,
 * чтобы клиент не зацикливался на пагинации.
 */
public final class AnthropicModelListHandler {

    /**
     * Ollama не хранит дату создания модели в /api/tags, поэтому
     * используется фиксированная дата. Клиенту это поле нужно только
     * для сортировки; фиксированное значение даёт стабильный порядок.
     */
    private static final String CREATED_AT = "2024-01-01T00:00:00Z";

    private AnthropicModelListHandler() {}

    public static void handle(HttpExchange ex) throws IOException {
        Http.setCors(ex);
        if (!Http.gate(ex)) return;
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            Http.writeError(ex, 405, "method not allowed");
            return;
        }

        List<OllamaClient.ModelInfo> installed = OllamaClient.getModelsInfo();

        JSONArray data = new JSONArray();
        for (OllamaClient.ModelInfo info : installed) {
            if (info.name == null || info.name.isEmpty()) continue;
            JSONObject item = new JSONObject();
            item.put("type", "model");
            item.put("id", info.name);
            item.put("display_name", displayName(info.name));
            item.put("created_at", CREATED_AT);
            data.put(item);
        }

        JSONObject resp = new JSONObject();
        resp.put("data", data);
        resp.put("has_more", false);
        if (data.length() > 0) {
            resp.put("first_id", data.getJSONObject(0).getString("id"));
            resp.put("last_id", data.getJSONObject(data.length() - 1).getString("id"));
        } else {
            resp.put("first_id", JSONObject.NULL);
            resp.put("last_id", JSONObject.NULL);
        }

        System.out.println("[MODELS] GET /anthropic/v1/models → " + data.length() + " model(s)");
        Http.writeJson(ex, 200, resp);
    }

    /**
     * Человекочитаемое имя для UI.
     * "llama3.2:latest"               → "llama3.2"
     * "ishumilin/deepseek-r1-coder-tools:8b" → "deepseek-r1-coder-tools:8b"
     */
    private static String displayName(String id) {
        String name = id;
        if (name.endsWith(":latest")) {
            name = name.substring(0, name.length() - ":latest".length());
        }
        int slash = name.lastIndexOf('/');
        if (slash >= 0 && slash < name.length() - 1) {
            name = name.substring(slash + 1);
        }
        return name.isEmpty() ? id : name;
    }
}