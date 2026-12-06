package ru.miacomsoft.api.hermes;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.core.OllamaClient;
import ru.miacomsoft.api.core.RuntimeState;

import java.io.IOException;
import java.util.List;
import java.util.Locale;

/**
 * GET /models       — список всех моделей Ollama (OpenAI-формат)
 * GET /v1/models    — то же (для OpenAI-клиентов, ожидающих префикс /v1)
 *
 * В поле "id" добавлен размер модели в ГБ, например:
 *   "qwen3.6:27b (16.2 GB)"
 * Это позволяет пользователю видеть размер прямо в выпадающем списке.
 * При получении запроса от клиента этот суффикс будет отрезан
 * (см. resolveRequestedModel в OpenAIChatHandler).
 */
public final class OpenAIModelsHandler {

    private OpenAIModelsHandler() {}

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

                String displayId = info.name;
                if (info.sizeBytes > 0) {
                    displayId += " (" + formatSize(info.sizeBytes) + ")";
                }

                JSONObject item = new JSONObject();
                item.put("id", displayId);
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

    private static String formatSize(long bytes) {
        double gb = bytes / 1024.0 / 1024.0 / 1024.0;
        return String.format(Locale.ROOT, "%.1f GB", gb);
    }
}