package ru.miacomsoft.api.hermes;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.core.ApiEndpointInfo;
import ru.miacomsoft.api.core.ApiEndpointRegistry;
import ru.miacomsoft.api.core.OllamaClient;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.utils.Http;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * GET /models       — все модели со ВСЕХ сохранённых endpoint'ов (OpenAI-формат)
 * GET /v1/models    — то же
 *
 * id = "<endpoint>/<model> (size)" — клиент может вернуть этот id обратно в
 * chat/completions; резолвер (resolveRequestedModel) корректно его разберёт.
 * Поле "active"=true помечает пару (endpoint+model), которая используется сейчас.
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

        String activeEp = RuntimeState.getActiveEndpointName();
        String activeModel = RuntimeState.getActiveModel();

        List<ApiEndpointInfo> endpoints = allEndpointsOrFallback();

        JSONArray data = new JSONArray();
        int total = 0;
        List<String> failures = new ArrayList<>();

        for (ApiEndpointInfo ep : endpoints) {
            List<OllamaClient.ModelInfo> models;
            try {
                models = OllamaClient.getModelsInfo(ep);
            } catch (Exception e) {
                failures.add(ep.name + ": " + e.getMessage());
                continue;
            }
            for (OllamaClient.ModelInfo info : models) {
                if (info.name == null || info.name.isEmpty()) continue;
                total++;

                String sizeSuffix = info.sizeBytes > 0
                        ? " (" + formatSize(info.sizeBytes) + ")"
                        : "";
                String id = ep.name + "/" + info.name + sizeSuffix;

                JSONObject item = new JSONObject();
                item.put("id", id);
                item.put("object", "model");
                item.put("created", 0L);
                item.put("owned_by", "endpoint:" + ep.name);
                item.put("endpoint", ep.name);
                item.put("endpoint_url", ep.url);
                item.put("model", info.name);
                item.put("active", ep.name.equals(activeEp) && info.name.equals(activeModel));
                if (info.sizeBytes > 0) item.put("size_bytes", info.sizeBytes);
                if (info.isEmbedding) item.put("is_embedding", true);
                data.put(item);
            }
        }

        // Ничего не нашли — вернём fallback, чтобы клиент не падал
        if (total == 0) {
            JSONObject fallback = new JSONObject();
            fallback.put("id", activeEp + "/" + activeModel);
            fallback.put("object", "model");
            fallback.put("created", 0L);
            fallback.put("owned_by", "endpoint:" + activeEp);
            fallback.put("endpoint", activeEp);
            fallback.put("endpoint_url", RuntimeState.getActiveEndpointUrl());
            fallback.put("model", activeModel);
            fallback.put("active", true);
            data.put(fallback);
        }

        JSONObject resp = new JSONObject();
        resp.put("object", "list");
        resp.put("data", data);

        System.out.println("[MODELS] GET " + ex.getRequestURI().getPath()
                + " → " + data.length() + " model(s) across "
                + endpoints.size() + " endpoint(s), active="
                + activeEp + "/" + activeModel
                + (failures.isEmpty() ? "" : ", failed=" + failures.size()));
        Http.writeJson(ex, 200, resp);
    }

    private static List<ApiEndpointInfo> allEndpointsOrFallback() {
        List<ApiEndpointInfo> all = new ArrayList<>(ApiEndpointRegistry.list());
        boolean activeInList = all.stream()
                .anyMatch(e -> e.name.equals(RuntimeState.getActiveEndpointName()));
        if (!activeInList) {
            all.add(0, new ApiEndpointInfo(
                    RuntimeState.getActiveEndpointName(),
                    RuntimeState.getActiveEndpointUrl(),
                    "", "runtime"));
        }
        return all;
    }

    private static String formatSize(long bytes) {
        double gb = bytes / 1024.0 / 1024.0 / 1024.0;
        return String.format(Locale.ROOT, "%.1f GB", gb);
    }
}