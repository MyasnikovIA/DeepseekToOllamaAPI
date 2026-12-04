package ru.miacomsoft.api;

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

/**
 * HTTP-клиент к Ollama upstream.
 *
 *   GET  /api/tags         — список моделей (синхронный, возвращает JSONObject)
 *   POST /api/chat         — стриминг NDJSON, каждая строка в onLine()
 *
 * Стриминг реализован через HttpResponse.BodyHandlers.ofInputStream():
 * тело ответа читается построчно, и каждая непустая строка сразу отдаётся
 * в коллбэк. Это позволяет AnthropicMessagesHandler переводить каждую
 * строку Ollama в SSE-фрейм Anthropic без буферизации всего ответа.
 */
final class OllamaClient {

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /** Синхронный вызов; блокирует до конца ответа или таймаута. */
    private static final Duration TAGS_TIMEOUT = Duration.ofSeconds(10);

    /**
     * Стриминговый вызов; должен жить до конца ответа. Таймаут — на всё тело,
     * поэтому для длинных генераций он большой (по умолчанию 10 минут).
     * Переопределяется через -Dollama.readTimeoutSec=N.
     */
    private static final Duration CHAT_TIMEOUT = Duration.ofSeconds(
            Integer.getInteger("ollama.readTimeoutSec", 600));

    private OllamaClient() {}

    // ============================================================
    //  GET /api/tags
    // ============================================================

    static JSONObject tags() throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder()
                .uri(URI.create(Main.OLLAMA_BASE_URL + "/api/tags"))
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

    // ============================================================
    //  POST /api/chat — стриминг
    // ============================================================

    /**
     * Коллбэки стрима. Все методы вызываются из потока чтения; после
     * onEnd() или onError() больше вызовов не будет.
     */
    interface StreamHandler {
        /** Одна непустая строка NDJSON из ответа Ollama. */
        void onLine(String line);
        /** Поток завершён без ошибок. */
        void onEnd();
        /** Ошибка (сеть, HTTP 4xx/5xx, parse). */
        void onError(Throwable t);
    }

    /**
     * Отправляет {@code requestBody} на /api/chat и читает ответ построчно.
     * Блокирует вызывающий поток до конца генерации — поэтому вызывать
     * из отдельного потока (в нашем случае — из пула HttpServer).
     */
    static void chatStream(JSONObject requestBody, StreamHandler handler) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(Main.OLLAMA_BASE_URL + "/api/chat"))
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