package ru.miacomsoft.api;

import org.json.JSONArray;
import org.json.JSONObject;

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

final class OllamaClient {

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private static final Duration TAGS_TIMEOUT = Duration.ofSeconds(10);
    private static final Duration CHAT_TIMEOUT = Duration.ofSeconds(
            Integer.getInteger("ollama.readTimeoutSec", 600));

    private OllamaClient() {}

    private static String base() {
        return AppConfig.current().ollamaUrl;
    }

    public static class ModelInfo {
        public String name;
        public long sizeBytes;
        public String family;
        public boolean isEmbedding;
    }

    // ============================================================
    //  GET /api/tags
    // ============================================================

    static JSONObject tags() throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(base() + "/api/tags"))
                .timeout(TAGS_TIMEOUT)
                .GET()
                .build();

        HttpResponse<String> resp = CLIENT.send(req,
                HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

        if (resp.statusCode() / 100 != 2) {
            throw new IOException("/api/tags returned HTTP " + resp.statusCode() + ": " + resp.body());
        }
        return new JSONObject(resp.body());
    }

    /**
     * Возвращает расширенную информацию о моделях.
     */
    public static List<ModelInfo> getModelsInfo() {
        List<ModelInfo> list = new ArrayList<>();
        try {
            JSONObject tags = tags();
            JSONArray models = tags.optJSONArray("models");
            if (models != null) {
                for (int i = 0; i < models.length(); i++) {
                    JSONObject m = models.optJSONObject(i);
                    if (m != null) {
                        ModelInfo info = new ModelInfo();
                        info.name = m.optString("name", "");
                        info.sizeBytes = m.optLong("size", 0);

                        JSONObject details = m.optJSONObject("details");
                        if (details != null) {
                            info.family = details.optString("family", "");
                        }

                        String lowerName = info.name.toLowerCase();
                        String lowerFam = info.family != null ? info.family.toLowerCase() : "";

                        // Модель считается эмбеддинговой, если в имени или семействе есть embed/bert
                        info.isEmbedding = lowerName.contains("embed") || lowerName.contains("bert")
                                || lowerFam.contains("bert");

                        if (!info.name.isEmpty()) list.add(info);
                    }
                }
            }
        } catch (Exception e) {
            System.out.println("[OllamaClient] failed to fetch models: " + e.getMessage());
        }
        return list;
    }

    // ============================================================
    //  POST /api/embed (или /api/embeddings)
    // ============================================================

    /**
     * Получает векторное представление (embedding) для текста.
     */
    public static JSONArray embed(String model, String text) throws IOException, InterruptedException {
        JSONObject body = new JSONObject();
        body.put("model", model);
        // В новых версиях Ollama используется "input", в старых "prompt"
        // Попробуем сначала новый формат, если не выйдет - старый.
        body.put("input", text);

        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(base() + "/api/embed"))
                .timeout(TAGS_TIMEOUT) // Embeddings обычно быстрые
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                .build();

        HttpResponse<String> resp = CLIENT.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

        if (resp.statusCode() / 100 != 2) {
            // Фолбэк на старый эндпоинт /api/embeddings
            body.remove("input");
            body.put("prompt", text);
            req = HttpRequest.newBuilder()
                    .uri(URI.create(base() + "/api/embeddings"))
                    .timeout(TAGS_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8))
                    .build();
            resp = CLIENT.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));

            if (resp.statusCode() / 100 != 2) {
                throw new IOException("/api/embed(s) returned HTTP " + resp.statusCode() + ": " + resp.body());
            }
        }

        JSONObject resObj = new JSONObject(resp.body());

        // Извлекаем массив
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
    //  POST /api/chat — стриминг
    // ============================================================

    interface StreamHandler {
        void onLine(String line);
        void onEnd();
        void onError(Throwable t);
    }

    static void chatStream(JSONObject requestBody, StreamHandler handler) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(base() + "/api/chat"))
                    .timeout(CHAT_TIMEOUT)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/x-ndjson")
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody.toString(), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<InputStream> resp = CLIENT.send(req, HttpResponse.BodyHandlers.ofInputStream());

            if (resp.statusCode() / 100 != 2) {
                String text;
                try (InputStream is = resp.body()) {
                    text = Http.readBody(is, 64 * 1024);
                }
                handler.onError(new IOException("/api/chat returned HTTP " + resp.statusCode() + ": " + text));
                return;
            }

            try (BufferedReader reader = new BufferedReader(new InputStreamReader(resp.body(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isEmpty()) continue;
                    handler.onLine(line);
                }
            }
            handler.onEnd();
        } catch (Throwable t) {
            handler.onError(t);
        }
    }
}