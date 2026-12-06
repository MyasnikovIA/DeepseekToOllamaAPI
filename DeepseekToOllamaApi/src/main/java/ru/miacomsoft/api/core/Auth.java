package ru.miacomsoft.api.core;

import com.sun.net.httpserver.HttpExchange;

import java.util.List;

/**
 * Проверка API Key по заголовкам запроса.
 *
 *   - apiKeys не пуст  → ключ запроса должен совпасть с одним из списка.
 *   - apiKeys пуст     → принимается любой непустой ключ.
 *   - ключа нет совсем → отказ (401).
 *
 * Ключ берётся из x-api-key (приоритет) или Authorization: Bearer.
 * OPTIONS обрабатывается в Http.gate() до вызова Auth.check().
 */
public final class Auth {

    private Auth() {
    }

    public static boolean check(HttpExchange ex, List<String> apiKeys) {
        String key = extractKey(ex);
        if (key == null || key.isEmpty()) {
            return false;
        }
        if (apiKeys == null || apiKeys.isEmpty()) {
            return true;
        }
        return apiKeys.contains(key);
    }

    private static String extractKey(HttpExchange ex) {
        String xKey = ex.getRequestHeaders().getFirst("x-api-key");
        if (xKey != null && !xKey.isBlank()) {
            return xKey.trim();
        }
        String auth = ex.getRequestHeaders().getFirst("Authorization");
        if (auth != null && auth.length() > 7
                && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return auth.substring(7).trim();
        }
        return null;
    }
}