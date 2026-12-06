package ru.miacomsoft.api.db;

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
 * Реестр именованных подключений к БД.
 *
 * Источники:
 *   1) config.json → "db_connections": [ {name, type, url, user, password}, ... ]
 *      загружается один раз при старте (см. Main → DbRegistry.loadFromJson).
 *   2) Команда "db: add ..." в runtime — добавляет подключение только в память.
 *
 * Все методы потокобезопасны (synchronized на внутренней LinkedHashMap —
 * порядок вставки сохраняется для стабильного вывода "db: list").
 */
public final class DbRegistry {

    private static final Map<String, DbConnectionInfo> connections = new LinkedHashMap<>();

    private DbRegistry() {}

    /** Загрузка/перезагрузка из JSON-массива (например, из AppConfig.dbConnections). */
    public static synchronized void loadFromJson(JSONArray arr) {
        connections.clear();
        if (arr == null) return;
        int ok = 0, skipped = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) { skipped++; continue; }
            DbConnectionInfo info = new DbConnectionInfo(
                    o.optString("name", ""),
                    o.optString("type", ""),
                    o.optString("url", ""),
                    o.optString("user", ""),
                    o.optString("password", "")
            );
            if (!info.isValid()) {
                Log.warn(LogSubsystem.CONFIG,
                        "db_connections[" + i + "] skipped: missing name or url");
                skipped++;
                continue;
            }
            if (connections.containsKey(info.name)) {
                Log.warn(LogSubsystem.CONFIG,
                        "db_connections[" + i + "] duplicate name skipped: " + info.name);
                skipped++;
                continue;
            }
            connections.put(info.name, info);
            ok++;
        }
        Log.info(LogSubsystem.CONFIG, "db_connections loaded: " + ok
                + (skipped > 0 ? " (skipped " + skipped + ")" : "")
                + (ok == 0 ? "" : " → " + String.join(", ", connections.keySet())));
    }

    public static synchronized DbConnectionInfo get(String name) {
        if (name == null) return null;
        return connections.get(name.trim());
    }

    public static synchronized boolean put(DbConnectionInfo info) {
        if (info == null || !info.isValid()) return false;
        connections.put(info.name, info);
        return true;
    }

    public static synchronized DbConnectionInfo remove(String name) {
        if (name == null) return null;
        return connections.remove(name.trim());
    }

    public static synchronized List<DbConnectionInfo> list() {
        return Collections.unmodifiableList(new ArrayList<>(connections.values()));
    }

    public static synchronized boolean isEmpty() {
        return connections.isEmpty();
    }

    public static synchronized int size() {
        return connections.size();
    }
}