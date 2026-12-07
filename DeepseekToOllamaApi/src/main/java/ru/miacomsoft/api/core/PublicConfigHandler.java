package ru.miacomsoft.api.core;

import com.sun.net.httpserver.HttpExchange;
import org.json.JSONObject;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Http;

import java.io.IOException;

/**
 * Публичный эндпоинт конфигурации для клиента:
 *
 *   GET /api/config/public
 *
 * Возвращает JSON с настройками по умолчанию, которые клиент
 * загружает в браузерные настройки (localStorage):
 *
 *   {
 *     "system_prompt": "<текст>",
 *     "temperature":   0.7
 *   }
 *
 * Клиент использует эти значения при ПЕРВОМ запуске. После того как
 * пользователь изменяет системный промпт или температуру в интерфейсе,
 * клиент сохраняет свои значения в localStorage и больше не перезаписывает
 * их. Изменённые значения отправляются обратно в теле запроса (/messages
 * или /chat/completions) — бэкенд добавляет к system свой tool-mode/fetch
 * блок, а temperature пробрасывает в Ollama.
 *
 * Аутентификация — как у остальных API (Authorization: Bearer или x-api-key).
 * CORS — разрешён.
 */
public final class PublicConfigHandler {

    private PublicConfigHandler() {}

    public static void handle(HttpExchange ex) throws IOException {
        Http.setCors(ex);
        if (!Http.gate(ex)) return;
        if (!"GET".equalsIgnoreCase(ex.getRequestMethod())) {
            Http.writeError(ex, 405, "method not allowed");
            return;
        }

        AppConfig cfg = AppConfig.current();
        JSONObject resp = new JSONObject();
        resp.put("system_prompt", cfg.systemPrompt == null ? "" : cfg.systemPrompt);
        resp.put("temperature", cfg.temperature);
        Http.writeJson(ex, 200, resp);
    }
}