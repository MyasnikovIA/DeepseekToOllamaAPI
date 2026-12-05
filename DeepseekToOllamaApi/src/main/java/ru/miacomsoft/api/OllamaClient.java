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

/**
 * HTTP-клиент к Ollama upstream.
 * Базовый URL берётся из AppConfig.current().ollamaUrl.
 */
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
            throw new IOException("/api/tags returned HTTP " + resp.statusCode()
                    + ": " + resp.body());
        }
        return new JSONObject(resp.body());
    }

    /**
     * Возвращает список имён установленных моделей.
     * Используется для команды "model: list" в чате.
     */
    public static List<String> getInstalledModels() {
        List<String> names = new ArrayList<>();
        try {
            JSONObject tags = tags();
            JSONArray models = tags.optJSONArray("models");
            if (models != null) {
                for (int i = 0; i < models.length(); i++) {
                    JSONObject m = models.optJSONObject(i);
                    if (m != null) {
                        String name = m.optString("name", "");
                        if (!name.isEmpty()) names.add(name);
                    }
                }
            }
        } catch (Exception e) {
            System.out.println("[OllamaClient] failed to fetch models: " + e.getMessage());
        }
        return names;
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
                    .POST(HttpRequest.BodyPublishers.ofString(
                            requestBody.toString(), StandardCharsets.UTF_8))
                    .build();

            HttpResponse<InputStream> resp = CLIENT.send(req,
                    HttpResponse.BodyHandlers.ofInputStream());

            if (resp.statusCode() / 100 != 2) {
                String text;
                try (InputStream is = resp.body()) {
                    text = Http.readBody(is, 64 * 1024);
                }
                handler.onError(new IOException("/api/chat returned HTTP "
                        + resp.statusCode() + ": " + text));
                return;
            }

            try (BufferedReader reader = new BufferedReader(
                    new InputStreamReader(resp.body(), StandardCharsets.UTF_8))) {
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