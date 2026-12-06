package ru.miacomsoft.api.core;

import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class RuntimeState {

    private static volatile String activeModel = AppConfig.DEFAULT_MODEL;
    private static volatile boolean embeddingMode = false;
    private static volatile String lastDbConnection = null;
    private static volatile String workspaceDirOverride = null;

    private static final Map<String, String> macros = new ConcurrentHashMap<>();
    private static volatile String workingDirectory = System.getProperty("user.dir", ".");
    private static volatile String lastReadDirectory = null;
    private static volatile long fetchCancelToken = 0L;

    private RuntimeState() {}

    public static String getActiveModel() { return activeModel; }
    public static boolean isEmbeddingMode() { return embeddingMode; }
    public static void setActiveModel(String model) { setActiveModel(model, false); }

    public static void setActiveModel(String model, boolean forceEmbed) {
        if (model != null && !model.isBlank()) {
            String cleanModel = model.replaceAll("\\s*\\([\\d.]+\\s*[GMKT]B\\)$", "").trim();
            activeModel = cleanModel;
            String lower = activeModel.toLowerCase();
            embeddingMode = forceEmbed || lower.contains("embed") || lower.contains("bert");
            Log.info(LogSubsystem.RUNTIME, "Active model: " + activeModel + " (Embedding Mode: " + embeddingMode + ")");
        }
    }

    public static String getEmbeddingModel() { return MemoryService.getEmbeddingModel(); }
    public static void setEmbeddingModel(String model) { MemoryService.setEmbeddingModel(model); }

    public static String getWorkingDirectory() { return workingDirectory; }
    public static void setWorkingDirectory(String dir) {
        if (dir != null && !dir.isBlank()) {
            workingDirectory = dir;
            Log.info(LogSubsystem.RUNTIME, "Working directory: " + workingDirectory);
        }
    }

    // ============================================================
    //  Workspace Directory (для создания файлов)
    // ============================================================

    public static String getWorkspaceDir() {
        if (workspaceDirOverride != null) return workspaceDirOverride;
        return AppConfig.current().workspaceDir;
    }

    public static void setWorkspaceDir(String dir) {
        if (dir != null && !dir.isBlank()) {
            workspaceDirOverride = dir;
            Log.info(LogSubsystem.RUNTIME, "Workspace directory overridden: " + workspaceDirOverride);
        }
    }

    public static void resetWorkspaceDir() {
        workspaceDirOverride = null;
        Log.info(LogSubsystem.RUNTIME, "Workspace directory reset to config: " + AppConfig.current().workspaceDir);
    }

    public static String getLastReadDirectory() { return lastReadDirectory; }
    public static void setLastReadDirectory(String dir) {
        if (dir != null && !dir.isBlank()) {
            lastReadDirectory = dir;
            Log.info(LogSubsystem.RUNTIME, "Last read directory: " + lastReadDirectory);
        }
    }

    public static String getLastDbConnection() { return lastDbConnection; }
    public static void setLastDbConnection(String name) {
        if (name != null && !name.isBlank()) {
            lastDbConnection = name;
            Log.info(LogSubsystem.RUNTIME, "Last DB connection set to: " + lastDbConnection);
        }
    }

    public static long getFetchCancelToken() { return fetchCancelToken; }
    public static void requestFetchCancel() {
        fetchCancelToken++;
        Log.info(LogSubsystem.RUNTIME, "Fetch cancel requested (token=" + fetchCancelToken + ")");
    }

    public static Map<String, String> getMacros() { return Collections.unmodifiableMap(macros); }
    public static String getMacro(String name) { return name == null ? null : macros.get(name); }
    public static void setMacro(String name, String value) {
        if (name == null || name.isBlank()) return;
        if (value == null) value = "";
        macros.put(name.trim(), value);
        Log.info(LogSubsystem.RUNTIME, "Macro set: " + name + " = " + value);
    }
    public static String removeMacro(String name) {
        if (name == null) return null;
        String prev = macros.remove(name);
        if (prev != null) Log.info(LogSubsystem.RUNTIME, "Macro removed: " + name);
        return prev;
    }
}