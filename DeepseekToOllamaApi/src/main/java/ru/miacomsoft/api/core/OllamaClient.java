package ru.miacomsoft.api.core;

import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;

public final class OllamaClient {

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private static final Duration TAGS_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration CHAT_TIMEOUT = Duration.ofSeconds(
            Integer.getInteger("ollama.readTimeoutSec", 600));

    /** Кэш: "<endpointUrl>|<model>" → поддерживает ли модель "thinking". */
    private static final Map<String, Boolean> THINKING_CACHE = new ConcurrentHashMap<>();

    private OllamaClient() {}

    // ============================================================
    //  Endpoint
    // ============================================================

    public static ApiEndpointInfo resolveEndpoint(ApiEndpointInfo explicit) {
        if (explicit != null) return explicit;
        String name = RuntimeState.getActiveEndpointName();
        ApiEndpointInfo ep = ApiEndpointRegistry.get(name);
        if (ep != null) return ep;
        return new ApiEndpointInfo(
                name == null || name.isBlank() ? RuntimeState.DEFAULT_ENDPOINT_NAME : name,
                AppConfig.current().ollamaUrl, "", "runtime");
    }

    public static ApiEndpointInfo resolveActiveEndpoint() {
        return resolveEndpoint(null);
    }

    // ============================================================
    //  ModelInfo
    // ============================================================

    public static class ModelInfo {
        public String name;
        public long sizeBytes;
        public String family;
        public boolean isEmbedding;
        public String endpointName;
        public String endpointUrl;
    }

    // ============================================================
    //  /api/tags
    // ============================================================

    public static JSONObject tags() throws IOException, InterruptedException {
        return tags(null);
    }

    public static JSONObject tags(ApiEndpointInfo ep) throws IOException, InterruptedException {
        ApiEndpointInfo resolved = resolveEndpoint(ep);
        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create(resolved.url + "/api/tags"))
                .timeout(TAGS_TIMEOUT)
                .GET();
        applyAuth(b, resolved);

        HttpResponse<String> resp = CLIENT.send(b.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

        if (resp.statusCode() / 100 != 2) {
            throw new IOException("/api/tags returned HTTP " + resp.statusCode()
                    + " from " + resolved.name + " (" + resolved.url + "): " + resp.body());
        }
        return new JSONObject(resp.body());
    }

    // ============================================================
    //  Список моделей
    // ============================================================

    public static List<ModelInfo> getModelsInfo() {
        return getModelsInfo(null);
    }

    public static List<ModelInfo> getModelsInfo(ApiEndpointInfo ep) {
        ApiEndpointInfo resolved = resolveEndpoint(ep);
        List<ModelInfo> list = new ArrayList<>();
        try {
            JSONObject tags = tags(resolved);
            JSONArray models = tags.optJSONArray("models");
            if (models != null) {
                for (int i = 0; i < models.length(); i++) {
                    JSONObject m = models.optJSONObject(i);
                    if (m != null) {
                        ModelInfo info = new ModelInfo();
                        info.name = m.optString("name", "");
                        info.sizeBytes = m.optLong("size", 0);
                        info.endpointName = resolved.name;
                        info.endpointUrl = resolved.url;

                        JSONObject details = m.optJSONObject("details");
                        if (details != null) {
                            info.family = details.optString("family", "");
                        }

                        String lowerName = info.name.toLowerCase();
                        String lowerFam = info.family != null ? info.family.toLowerCase() : "";

                        info.isEmbedding = lowerName.contains("embed") || lowerName.contains("bert")
                                || lowerFam.contains("bert");

                        if (!info.name.isEmpty()) list.add(info);
                    }
                }
            }
        } catch (Exception e) {
            Log.warn(LogSubsystem.OLLAMA, "failed to fetch models from "
                    + resolved.name + " (" + resolved.url + "): " + e.getMessage());
        }
        return list;
    }

    // ============================================================
    //  /api/show — поддержка thinking
    // ============================================================

    /**
     * Проверяет, объявляет ли модель capability "thinking" через /api/show.
     * Результат кэшируется по (url, model). При ошибке — считаем "true"
     * (чтобы не ломать функционал — лучше один лишний 400 и fallback,
     * чем молча отключить thinking для модели, которая его поддерживает).
     */
    public static boolean supportsThinking(ApiEndpointInfo ep, String model) {
        if (model == null || model.isBlank()) return false;
        ApiEndpointInfo resolved = resolveEndpoint(ep);
        String cacheKey = resolved.url + "|" + model;
        Boolean cached = THINKING_CACHE.get(cacheKey);
        if (cached != null) return cached;

        boolean supports = true; // по умолчанию считаем, что да
        try {
            JSONObject body = new JSONObject();
            body.put("name", model);

            HttpRequest.Builder b = HttpRequest.newBuilder()
                    .uri(URI.create(resolved.url + "/api/show"))
                    .timeout(TAGS_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
            applyAuth(b, resolved);

            HttpResponse<String> resp = CLIENT.send(b.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

            if (resp.statusCode() / 100 == 2) {
                JSONObject obj = new JSONObject(resp.body());
                JSONArray caps = obj.optJSONArray("capabilities");
                boolean found = false;
                if (caps != null) {
                    for (int i = 0; i < caps.length(); i++) {
                        if ("thinking".equals(caps.optString(i))) {
                            found = true;
                            break;
                        }
                    }
                }
                supports = found;
                Log.info(LogSubsystem.OLLAMA, "supportsThinking "
                        + resolved.name + "/" + model + " → " + supports);
            } else {
                Log.warn(LogSubsystem.OLLAMA, "/api/show returned HTTP " + resp.statusCode()
                        + " for " + resolved.name + "/" + model + " — assuming thinking supported");
            }
        } catch (Exception e) {
            Log.warn(LogSubsystem.OLLAMA, "supportsThinking probe failed for "
                    + resolved.name + "/" + model + ": " + e.getMessage()
                    + " — assuming thinking supported");
        }

        THINKING_CACHE.put(cacheKey, supports);
        return supports;
    }

    // ============================================================
    //  /api/embed(s)
    // ============================================================

    public static JSONArray embed(String model, String text) throws IOException, InterruptedException {
        return embed(null, model, text);
    }

    public static JSONArray embed(ApiEndpointInfo ep, String model, String text)
            throws IOException, InterruptedException {
        ApiEndpointInfo resolved = resolveEndpoint(ep);

        JSONObject body = new JSONObject();
        body.put("model", model);
        body.put("input", text);

        HttpRequest.Builder b = HttpRequest.newBuilder()
                .uri(URI.create(resolved.url + "/api/embed"))
                .timeout(TAGS_TIMEOUT)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
        applyAuth(b, resolved);

        HttpResponse<String> resp = CLIENT.send(b.build(),
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

        if (resp.statusCode() / 100 != 2) {
            body.remove("input");
            body.put("prompt", text);

            HttpRequest.Builder b2 = HttpRequest.newBuilder()
                    .uri(URI.create(resolved.url + "/api/embeddings"))
                    .timeout(TAGS_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8));
            applyAuth(b2, resolved);

            resp = CLIENT.send(b2.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

            if (resp.statusCode() / 100 != 2) {
                throw new IOException("/api/embed(s) returned HTTP " + resp.statusCode()
                        + " from " + resolved.name + ": " + resp.body());
            }
        }

        JSONObject resObj = new JSONObject(resp.body());

        if (resObj.has("embeddings")) {
            JSONArray embeddings = resObj.optJSONArray("embeddings");
            if (embeddings != null && embeddings.length() > 0) {
                return embeddings.optJSONArray(0);
            }
        } else if (resObj.has("embedding")) {
            return resObj.optJSONArray("embedding");
        }

        throw new IOException("Failed to parse embeddings response: " + resp.body());
    }

    // ============================================================
    //  /api/chat (streaming)
    // ============================================================

    interface StreamHandler {
        void onLine(String line);
        void onEnd();
        void onError(Throwable t);
    }

    static void chatStream(JSONObject requestBody, StreamHandler handler, BooleanSupplier isCancelled) {
        chatStream(null, requestBody, handler, isCancelled);
    }

    static void chatStream(ApiEndpointInfo ep, JSONObject requestBody,
                           StreamHandler handler, BooleanSupplier isCancelled) {
        ApiEndpointInfo resolved = resolveEndpoint(ep);
        try {
            HttpRequest.Builder b = HttpRequest.newBuilder()
                    .uri(URI.create(resolved.url + "/api/chat"))
                    .timeout(CHAT_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/x-ndjson")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            requestBody.toString(), StandardCharsets.UTF_8));
            applyAuth(b, resolved);

            HttpResponse<InputStream> resp = CLIENT.send(b.build(),
                    HttpResponse.BodyHandlers.ofInputStream());

            if (resp.statusCode() / 100 != 2) {
                String text;
                try (InputStream is = resp.body()) {
                    text = Http.readBody(is, 64 * 1024);
                }
                handler.onError(new IOException("/api/chat returned HTTP " + resp.statusCode()
                        + " from " + resolved.name + ": " + text));
                return;
            }

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(resp.body(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (isCancelled != null && isCancelled.getAsBoolean()) {
                        Log.info(LogSubsystem.OLLAMA, "Ollama stream cancelled by client");
                        break;
                    }
                    if (line.isEmpty()) continue;
                    handler.onLine(line);
                }
            }
            handler.onEnd();
        } catch (Throwable t) {
            handler.onError(t);
        }
    }

    // ============================================================
    //  Helpers
    // ============================================================

    private static void applyAuth(HttpRequest.Builder b, ApiEndpointInfo ep) {
        if (ep != null && ep.apiKey != null && !ep.apiKey.isEmpty()) {
            b.header("Authorization", "Bearer " + ep.apiKey);
        }
    }
}