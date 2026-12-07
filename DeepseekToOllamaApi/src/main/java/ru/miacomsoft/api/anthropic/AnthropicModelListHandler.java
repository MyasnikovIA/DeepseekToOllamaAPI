package ru.miacomsoft.api.anthropic;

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
 * GET /anthropic/v1/models
 *
 * Возвращает модели со ВСЕХ сохранённых endpoint'ов в Anthropic Models API.
 * id = "<endpoint>/<model> (size)". display_name содержит тот же путь с пробелами.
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

        String activeEp = RuntimeState.getActiveEndpointName();
        String activeModel = RuntimeState.getActiveModel();

        List<ApiEndpointInfo> endpoints = allEndpointsOrFallback();

        JSONArray data = new JSONArray();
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

                String sizeSuffix = info.sizeBytes > 0
                        ? " (" + formatSize(info.sizeBytes) + ")"
                        : "";
                String id = ep.name + "/" + info.name + sizeSuffix;

                JSONObject item = new JSONObject();
                item.put("type", "model");
                item.put("id", id);
                item.put("display_name", ep.name + " / " + displayName(info.name) + sizeSuffix);
                item.put("created_at", CREATED_AT);
                item.put("endpoint", ep.name);
                item.put("model", info.name);
                item.put("active", ep.name.equals(activeEp) && info.name.equals(activeModel));
                data.put(item);
            }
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

        System.out.println("[MODELS] GET /anthropic/v1/models → "
                + data.length() + " model(s) across "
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

    private static String displayName(String id) {
        String name = id;
        if (name.endsWith(":latest")) {
            name = name.substring(0, name.length() - ":latest".length());
        }
        return name.isEmpty() ? id : name;
    }

    private static String formatSize(long bytes) {
        double gb = bytes / 1024.0 / 1024.0 / 1024.0;
        return String.format(Locale.ROOT, "%.1f GB", gb);
    }
}