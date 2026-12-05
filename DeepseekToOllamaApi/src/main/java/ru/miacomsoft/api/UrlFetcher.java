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
 *
 * Диагностика — на уровне DEBUG (LogSubsystem.URL). По умолчанию INFO,
 * поэтому ничего лишнего в консоли не появляется. Включить:
 *   log: debug url
 */
public final class UrlFetcher {

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    private static final Pattern HTML_TAG_PATTERN = Pattern.compile("<[^>]*>");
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
        if (Log.isDebugEnabled(LogSubsystem.URL)) {
            Log.debug(LogSubsystem.URL, "fetch: " + urlStr);
        }
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(urlStr))
                    .header("User-Agent", "Mozilla/5.0 (DeepSeekProxy)")
                    .timeout(Duration.ofSeconds(20))
                    .GET()
                    .build();

            HttpResponse<InputStream> resp = CLIENT.send(req, HttpResponse.BodyHandlers.ofInputStream());
            if (resp.statusCode() / 100 != 2) {
                Log.warn(LogSubsystem.URL, "HTTP " + resp.statusCode() + " for " + urlStr);
                return new Result("HTTP Error: " + resp.statusCode(), null, null);
            }

            String contentType = resp.headers().firstValue("Content-Type").orElse("text/plain").toLowerCase();

            if (contentType.startsWith("image/")) {
                try (InputStream is = resp.body()) {
                    byte[] bytes = is.readAllBytes();
                    String base64 = Base64.getEncoder().encodeToString(bytes);
                    if (Log.isDebugEnabled(LogSubsystem.URL)) {
                        Log.debug(LogSubsystem.URL, "image: " + bytes.length + "B, "
                                + contentType + " ← " + urlStr);
                    }
                    return new Result(null, base64, contentType);
                }
            }

            try (InputStream is = resp.body()) {
                String text = new String(is.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
                if (contentType.contains("text/html")) {
                    text = HTML_TAG_PATTERN.matcher(text).replaceAll(" ");
                    text = text.replaceAll("\\s+", " ").trim();
                }
                if (Log.isDebugEnabled(LogSubsystem.URL)) {
                    Log.debug(LogSubsystem.URL, "text: " + text.length() + " chars, "
                            + contentType + " ← " + urlStr);
                }
                return new Result(text, null, contentType);
            }

        } catch (Exception e) {
            Log.warn(LogSubsystem.URL, "fetch error for " + urlStr + ": " + e.getMessage());
            return new Result("Fetch error: " + e.getMessage(), null, null);
        }
    }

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