package ru.miacomsoft.api.anthropic;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.core.OllamaClient;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * GET /anthropic/v1/models
 *
 * Возвращает список всех моделей, установленных в Ollama, в формате
 * Anthropic Models API.
 *
 * В поля "id" и "display_name" добавлен размер модели в ГБ.
 * Например: "qwen3.6:27b (16.2 GB)".
 * При получении запроса этот суффикс будет отрезан.
 */
public final class AnthropicModelListHandler {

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

            String sizeSuffix = info.sizeBytes > 0
                    ? " (" + formatSize(info.sizeBytes) + ")"
                    : "";

            String idWithSize = info.name + sizeSuffix;

            JSONObject item = new JSONObject();
            item.put("type", "model");
            item.put("id", idWithSize);
            item.put("display_name", displayName(info.name) + sizeSuffix);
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

    private static String formatSize(long bytes) {
        double gb = bytes / 1024.0 / 1024.0 / 1024.0;
        return String.format(Locale.ROOT, "%.1f GB", gb);
    }
}