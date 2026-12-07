package ru.miacomsoft.api.core;

/**
 * Описание одного именованного API-endpoint'а (Ollama-совместимого или совместимого с OpenAI/Anthropic).
 *
 * Поля:
 *   name   — уникальное имя точки подключения (используется в командах `model:use <name> <model>`,
 *            а также в id моделей вида "<name>/<model>");
 *   url    — базовый URL endpoint'а (без завершающего слэша); например http://127.0.0.1:11434
 *            или https://api.openai.com;
 *   apiKey — API-ключ (пустая строка = локальный endpoint без авторизации);
 *   source — "config" | "memory" | "runtime";
 *            config  — из config.json → "api_endpoints";
 *            memory  — из долговременной памяти (category="api_endpoint"), переживает рестарт;
 *            runtime — добавлен командой `model:add` в текущей сессии (но обычно пишется в memory).
 *
 * URL нормализуется (срезаются завершающие слэши), чтобы сравнения и склейки были безопасны.
 */
public final class ApiEndpointInfo {

    public final String name;
    public final String url;
    public final String apiKey;
    public final String source;

    public ApiEndpointInfo(String name, String url, String apiKey, String source) {
        this.name = name == null ? "" : name.trim();

        String u = url == null ? "" : url.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        this.url = u;

        this.apiKey = apiKey == null ? "" : apiKey.trim();
        this.source = source == null ? "" : source.trim();
    }

    public boolean isValid() {
        return !name.isBlank() && !url.isBlank();
    }

    /** Локальный/приватный endpoint (без API-ключа). */
    public boolean isLocal() {
        if (apiKey.isEmpty()) return true;
        String lower = url.toLowerCase();
        return lower.contains("127.0.0.1")
                || lower.contains("localhost")
                || lower.contains("192.168.")
                || lower.contains("10.")
                || lower.contains("172.16.")
                || lower.contains("172.17.")
                || lower.contains("172.18.")
                || lower.contains("172.19.")
                || lower.contains("172.2")
                || lower.contains("172.30.")
                || lower.contains("172.31.");
    }

    /** Маскированный API-ключ для логов/вывода. */
    public String maskedApiKey() {
        if (apiKey.isEmpty()) return "<none>";
        if (apiKey.length() <= 6) return "****";
        return apiKey.substring(0, 4) + "…" + apiKey.substring(apiKey.length() - 2);
    }

    @Override
    public String toString() {
        return "ApiEndpointInfo{name='" + name + "', url='" + url
                + "', source='" + source + "', apiKey=" + maskedApiKey() + "}";
    }
}