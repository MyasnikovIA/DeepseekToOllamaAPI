package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.utils.SseWriter;
import ru.miacomsoft.api.utils.UrlFetcher;

import java.io.IOException;
import java.io.OutputStream;

/**
 * Команда "url: <link>" — загрузка контента по ссылке.
 * Текст показывается как есть, изображение — как markdown-картинка.
 */
public class UrlCommand implements Command {

    @Override
    public boolean matches(String input) {
        return input.toLowerCase().startsWith("url:");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
        String url = input.substring(4).trim();
        System.out.println("[URL] Fetching: " + url);

        Http.setCors(ex);
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);

        OutputStream os = ex.getResponseBody();
        SseWriter sse = new SseWriter(os);

        try {
            sse.startMessage("url-fetcher");

            UrlFetcher.Result res = UrlFetcher.fetch(url);

            if (res.base64Image != null) {
                sse.textDelta("![Image](" + url + ")");
            } else if (res.text != null) {
                sse.textDelta("```text\n" + res.text + "\n```");
            } else {
                sse.textDelta("Failed to load content from: " + url);
            }

            sse.finish("end_turn");
        } catch (Exception e) {
            sse.fail("URL fetch failed: " + e.getMessage());
        }
    }

    @Override
    public String getName() {
        return "url: <link>";
    }

    @Override
    public String getDescription() {
        return "Fetch content from a URL. Text is extracted, images are passed to vision models.";
    }
}