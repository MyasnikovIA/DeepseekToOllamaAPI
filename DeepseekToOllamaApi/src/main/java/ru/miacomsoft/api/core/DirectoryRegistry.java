package ru.miacomsoft.api.core;

import org.json.JSONArray;
import org.json.JSONObject;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Реестр именованных каталогов.
 * Позволяет LLM и пользователю ссылаться на каталоги по имени (например, @web).
 * Если имя не указано, путь разрешается относительно workspaceDir.
 */
public final class DirectoryRegistry {

    private static final Map<String, DirectoryInfo> directories = new LinkedHashMap<>();

    private DirectoryRegistry() {}

    public static synchronized void loadFromJson(JSONArray arr) {
        directories.clear();
        if (arr == null) return;
        int ok = 0, skipped = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) { skipped++; continue; }
            DirectoryInfo info = new DirectoryInfo(
                    o.optString("name", ""),
                    o.optString("path", ""),
                    "config"
            );
            if (!info.isValid()) {
                Log.warn(LogSubsystem.CONFIG, "named_directories[" + i + "] skipped: missing name or path");
                skipped++;
                continue;
            }
            if (directories.containsKey(info.name)) {
                Log.warn(LogSubsystem.CONFIG, "named_directories[" + i + "] duplicate name skipped: " + info.name);
                skipped++;
                continue;
            }
            directories.put(info.name, info);
            ok++;
        }
        Log.info(LogSubsystem.CONFIG, "named_directories loaded from config: " + ok
                + (skipped > 0 ? " (skipped " + skipped + ")" : "")
                + (ok == 0 ? "" : " → " + String.join(", ", directories.keySet())));
    }

    public static synchronized DirectoryInfo get(String name) {
        if (name == null) return null;
        return directories.get(name.trim());
    }

    public static synchronized boolean put(DirectoryInfo info) {
        if (info == null || !info.isValid()) return false;
        DirectoryInfo prev = directories.put(info.name, info);
        if (prev != null && !prev.source.equals(info.source)) {
            Log.info(LogSubsystem.CONFIG, "named directory '" + info.name + "' source changed: "
                    + (prev.source.isEmpty() ? "?" : prev.source) + " → " + info.source);
        }
        return true;
    }

    public static synchronized DirectoryInfo remove(String name) {
        if (name == null) return null;
        return directories.remove(name.trim());
    }

    public static synchronized List<DirectoryInfo> list() {
        return Collections.unmodifiableList(new ArrayList<>(directories.values()));
    }

    public static synchronized boolean isEmpty() {
        return directories.isEmpty();
    }

    public static synchronized int size() {
        return directories.size();
    }

    /**
     * Разрешает путь для записи файлов.
     * Если путь начинается с "@name/", используется именованный каталог.
     * Иначе — относительно workspaceDir.
     */
    public static Path resolvePath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            throw new IllegalArgumentException("Path is empty");
        }

        AppConfig cfg = AppConfig.current();
        Path workspace = Paths.get(cfg.workspaceDir).toAbsolutePath().normalize();

        // Именованный каталог @name/path
        if (rawPath.startsWith("@")) {
            String withoutAt = rawPath.substring(1);
            int slash = withoutAt.indexOf('/');
            if (slash < 0) slash = withoutAt.indexOf('\\');

            if (slash > 0) {
                String name = withoutAt.substring(0, slash);
                String subPath = withoutAt.substring(slash + 1);
                DirectoryInfo dir = get(name);
                if (dir == null) {
                    throw new IllegalArgumentException("Named directory '@" + name + "' not found. Use `dir: list` to see available directories.");
                }
                return Paths.get(dir.path).resolve(subPath).normalize();
            } else {
                // Если просто @name без подпути
                DirectoryInfo dir = get(withoutAt);
                if (dir == null) {
                    throw new IllegalArgumentException("Named directory '@" + withoutAt + "' not found.");
                }
                return Paths.get(dir.path).normalize();
            }
        }

        // Обычный путь: абсолютный или относительный
        Path p = Paths.get(rawPath);
        if (p.isAbsolute()) {
            return p.normalize();
        }
        return workspace.resolve(p).normalize();
    }
}