package ru.miacomsoft.api.anthropic;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONArray;
import ru.miacomsoft.api.core.OllamaClient;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Locale;

/**
 * Отдельный путь для случая, когда клиент запрашивает embedding-модель
 * (см. AnthropicModelResolver.isEmbeddingModel). Возвращает вектор
 * в виде ```json [...]``` блока через SSE. Не проходит через
 * FetchOrchestrator — нет смысла парсить директивы у вектора.
 */
public final class AnthropicEmbeddingHandler {

    private AnthropicEmbeddingHandler() {}

    public static void handle(HttpExchange ex,
                              AnthropicModelResolver.ResolvedModel model,
                              String text) throws IOException {
        Log.info(LogSubsystem.EMBED, "Generating vector for text length=" + text.length()
                + " using model=" + model.resolved());

        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);

        OutputStream os = ex.getResponseBody();
        SseWriter sse = new SseWriter(os);

        try {
            sse.startMessage(model.requested());

            try {
                JSONArray vector = OllamaClient.embed(model.resolved(), text);
                StringBuilder sb = new StringBuilder();
                sb.append("```json\n[\n");
                int len = vector.length();
                for (int i = 0; i < len; i++) {
                    sb.append("  ").append(String.format(Locale.ROOT, "%.6f", vector.getDouble(i)));
                    if (i < len - 1) sb.append(",");
                    sb.append("\n");
                }
                sb.append("]\n```");
                sse.textDelta(sb.toString());
            } catch (Exception e) {
                sse.textDelta("❌ Embedding failed: " + e.getMessage());
            }

            sse.finish("end_turn");
        } catch (Exception e) {
            sse.fail("Embedding error: " + e.getMessage());
        }
    }
}