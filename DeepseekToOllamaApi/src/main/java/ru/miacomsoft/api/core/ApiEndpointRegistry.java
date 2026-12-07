package ru.miacomsoft.api.core;

import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Реестр именованных API-endpoint'ов.
 *
 * Источники (в порядке загрузки на старте):
 *   1) config.json → "api_endpoints": [ {name, url, api_key}, ... ]
 *      source="config";
 *   2) Долговременная память — записи category="api_endpoint".
 *      source="memory". Перезаписывают одноимённые из config.json.
 *   3) Команда `model:add ...` в runtime — source="runtime" (обычно сразу
 *      кладётся в память, поэтому переживает рестарт как "memory").
 *
 * Все методы потокобезопасны (synchronized на LinkedHashMap — порядок
 * вставки сохраняется для стабильного вывода `model:endpoints`).
 */
public final class ApiEndpointRegistry {

    private static final Map<String, ApiEndpointInfo> endpoints = new LinkedHashMap<>();

    private ApiEndpointRegistry() {}

    /** Загрузка/перезагрузка из config.json. Все элементы помечаются source="config". */
    public static synchronized void loadFromJson(JSONArray arr) {
        endpoints.clear();
        if (arr == null) return;

        int ok = 0, skipped = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) { skipped++; continue; }

            ApiEndpointInfo info = new ApiEndpointInfo(
                    o.optString("name", ""),
                    o.optString("url", ""),
                    o.optString("api_key", ""),
                    "config"
            );

            if (!info.isValid()) {
                Log.warn(LogSubsystem.CONFIG,
                        "api_endpoints[" + i + "] skipped: missing name or url");
                skipped++;
                continue;
            }
            if (endpoints.containsKey(info.name)) {
                Log.warn(LogSubsystem.CONFIG,
                        "api_endpoints[" + i + "] duplicate name skipped: " + info.name);
                skipped++;
                continue;
            }
            endpoints.put(info.name, info);
            ok++;
        }
        Log.info(LogSubsystem.CONFIG, "api_endpoints loaded from config: " + ok
                + (skipped > 0 ? " (skipped " + skipped + ")" : "")
                + (ok == 0 ? "" : " → " + String.join(", ", endpoints.keySet())));
    }

    public static synchronized ApiEndpointInfo get(String name) {
        if (name == null) return null;
        return endpoints.get(name.trim());
    }

    public static synchronized boolean put(ApiEndpointInfo info) {
        if (info == null || !info.isValid()) return false;
        ApiEndpointInfo prev = endpoints.put(info.name, info);
        if (prev != null && !prev.source.equals(info.source)) {
            Log.info(LogSubsystem.CONFIG,
                    "api endpoint '" + info.name + "' source changed: "
                            + (prev.source.isEmpty() ? "?" : prev.source)
                            + " → "
                            + (info.source.isEmpty() ? "?" : info.source));
        }
        return true;
    }

    public static synchronized ApiEndpointInfo remove(String name) {
        if (name == null) return null;
        return endpoints.remove(name.trim());
    }

    public static synchronized List<ApiEndpointInfo> list() {
        return Collections.unmodifiableList(new ArrayList<>(endpoints.values()));
    }

    public static synchronized boolean isEmpty() {
        return endpoints.isEmpty();
    }

    public static synchronized int size() {
        return endpoints.size();
    }

    /** Сводка: "local(config), remote1(memory)" — удобно для лога на старте. */
    public static synchronized String summaryWithSources() {
        if (endpoints.isEmpty()) return "<none>";
        StringBuilder sb = new StringBuilder();
        for (ApiEndpointInfo c : endpoints.values()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(c.name).append('(')
                    .append(c.source.isEmpty() ? "?" : c.source)
                    .append(')');
        }
        return sb.toString();
    }

    /** Имя endpoint'а по умолчанию — первый добавленный. */
    public static synchronized String firstEndpointName() {
        return endpoints.isEmpty() ? null : endpoints.keySet().iterator().next();
    }
}