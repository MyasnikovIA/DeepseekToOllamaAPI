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
 * Источники (в порядке загрузки на старте):
 *   1) config.json → "db_connections": [ {name, type, url, user, password}, ... ]
 *      загружается один раз при старте (см. Main → DbRegistry.loadFromJson).
 *      source="config".
 *   2) Долговременная память — записи category="db_connection".
 *      Восстанавливаются через MemoryService.rehydrateDbConnections().
 *      source="memory". Перезаписывают одноимённые из config.json.
 *   3) Команда "db: add ..." в runtime — добавляет подключение только в память
 *      процесса (не переживает рестарт). source="runtime".
 *
 * Все методы потокобезопасны (synchronized на внутренней LinkedHashMap —
 * порядок вставки сохраняется для стабильного вывода "db: list").
 */
public final class DbRegistry {

    private static final Map<String, DbConnectionInfo> connections = new LinkedHashMap<>();

    private DbRegistry() {}

    /**
     * Загрузка/перезагрузка из JSON-массива (например, из AppConfig.dbConnections).
     * Все элементы помечаются source="config".
     */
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
                    o.optString("password", ""),
                    "config"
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
        Log.info(LogSubsystem.CONFIG, "db_connections loaded from config: " + ok
                + (skipped > 0 ? " (skipped " + skipped + ")" : "")
                + (ok == 0 ? "" : " → " + String.join(", ", connections.keySet())));
    }

    public static synchronized DbConnectionInfo get(String name) {
        if (name == null) return null;
        return connections.get(name.trim());
    }

    /**
     * Регистрирует/обновляет подключение. Если имя уже было зарегистрировано
     * с другим source — пишет в лог, чтобы пользователь видел, что произошло
     * (например, config-запись перекрыта memory-записью на старте).
     */
    public static synchronized boolean put(DbConnectionInfo info) {
        if (info == null || !info.isValid()) return false;
        DbConnectionInfo prev = connections.put(info.name, info);
        if (prev != null && !prev.source.equals(info.source)) {
            Log.info(LogSubsystem.CONFIG,
                    "db connection '" + info.name + "' source changed: "
                            + (prev.source.isEmpty() ? "?" : prev.source)
                            + " → "
                            + (info.source.isEmpty() ? "?" : info.source));
        }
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

    /** Сводка: "name1(memory), name2(config)" — удобно для лога на старте. */
    public static synchronized String summaryWithSources() {
        if (connections.isEmpty()) return "<none>";
        StringBuilder sb = new StringBuilder();
        for (DbConnectionInfo c : connections.values()) {
            if (sb.length() > 0) sb.append(", ");
            sb.append(c.name).append('(')
                    .append(c.source.isEmpty() ? "?" : c.source)
                    .append(')');
        }
        return sb.toString();
    }
}