package ru.miacomsoft.api;

import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * Утилита для загрузки контента по URL.
 * Поддерживает текст (включая HTML, с вырезанием тегов) и изображения (конвертирует в BASE64).
 */
public final class UrlFetcher {

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    // Простой регэксп для вырезания HTML-тегов, чтобы не подключать Jsoup
    private static final Pattern HTML_TAG_PATTERN = Pattern.compile("<[^>]*>");
    // Регэксп для поиска markdown-картинок в истории: ![alt](http...)
    private static final Pattern MD_IMAGE_PATTERN = Pattern.compile("!\\[.*?\\]\\((https?://[^\\)]+)\\)");

    public static class Result {
        public final String text;
        public final String base64Image;
        public final String mimeType;

        public Result(String text, String base64Image, String mimeType) {
            this.text = text;
            this.base64Image = base64Image;
            this.mimeType = mimeType;
        }
    }

    private UrlFetcher() {}

    public static Result fetch(String urlStr) {
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(urlStr))
                    .header("User-Agent", "Mozilla/5.0 (DeepSeekProxy)")
                    .timeout(Duration.ofSeconds(20))
                    .GET()
                    .build();

            HttpResponse<InputStream> resp = CLIENT.send(req, HttpResponse.BodyHandlers.ofInputStream());
            if (resp.statusCode() / 100 != 2) {
                return new Result("HTTP Error: " + resp.statusCode(), null, null);
            }

            String contentType = resp.headers().firstValue("Content-Type").orElse("text/plain").toLowerCase();

            // --- Обработка изображений ---
            if (contentType.startsWith("image/")) {
                try (InputStream is = resp.body()) {
                    byte[] bytes = is.readAllBytes();
                    String base64 = Base64.getEncoder().encodeToString(bytes);
                    return new Result(null, base64, contentType);
                }
            }

            // --- Обработка текста ---
            try (InputStream is = resp.body()) {
                String text = new String(is.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                if (contentType.contains("text/html")) {
                    text = HTML_TAG_PATTERN.matcher(text).replaceAll(" ");
                    text = text.replaceAll("\\s+", " ").trim(); // Схлопываем пробелы
                }
                return new Result(text, null, contentType);
            }

        } catch (Exception e) {
            return new Result("Fetch error: " + e.getMessage(), null, null);
        }
    }

    /**
     * Ищет в тексте ссылки на картинки (markdown формат) и возвращает их URL.
     */
    public static java.util.List<String> extractImageUrls(String text) {
        java.util.List<String> urls = new java.util.ArrayList<>();
        if (text == null || text.isEmpty()) return urls;

        java.util.regex.Matcher m = MD_IMAGE_PATTERN.matcher(text);
        while (m.find()) {
            urls.add(m.group(1));
        }
        return urls;
    }
}