package ru.miacomsoft.api.core;

import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

public final class RuntimeState {

    /** Имя псевдо-endpoint'а, соответствующего cfg.ollama_url (историческое поведение). */
    public static final String DEFAULT_ENDPOINT_NAME = "local";

    private static volatile String activeModel = AppConfig.DEFAULT_MODEL;
    /** Имя активного API-endpoint'а; null = использовать DEFAULT_ENDPOINT_NAME (cfg.ollamaUrl). */
    private static volatile String activeEndpointName = null;
    private static volatile boolean embeddingMode = false;
    private static volatile String lastDbConnection = null;
    private static volatile String workspaceDirOverride = null;

    private static final Map<String, String> macros = new ConcurrentHashMap<>();
    private static volatile String workingDirectory = System.getProperty("user.dir", ".");
    private static volatile String lastReadDirectory = null;
    private static volatile long fetchCancelToken = 0L;

    private RuntimeState() {}

    public static String getActiveModel() { return activeModel; }

    /**
     * Имя активного endpoint'а: явно заданное, либо DEFAULT_ENDPOINT_NAME (cfg.ollamaUrl).
     * Гарантированно возвращает не-null непустую строку.
     */
    public static String getActiveEndpointName() {
        String n = activeEndpointName;
        if (n == null || n.isBlank()) return DEFAULT_ENDPOINT_NAME;
        return n;
    }

    /**
     * Базовый URL активного endpoint'а (или cfg.ollama_url, если активен "local"
     * и в реестре нет переопределения "local").
     */
    public static String getActiveEndpointUrl() {
        String name = getActiveEndpointName();
        ApiEndpointInfo ep = ApiEndpointRegistry.get(name);
        if (ep != null) return ep.url;
        // Fallback — cfg.ollamaUrl (например, для псевдо-endpoint'а "local").
        return AppConfig.current().ollamaUrl;
    }

    public static String getActiveEndpointApiKey() {
        String name = getActiveEndpointName();
        ApiEndpointInfo ep = ApiEndpointRegistry.get(name);
        return ep == null ? "" : ep.apiKey;
    }

    public static boolean isEmbeddingMode() { return embeddingMode; }

    public static void setActiveModel(String model) {
        setActiveModel(model, null, false);
    }

    public static void setActiveModel(String model, boolean forceEmbed) {
        setActiveModel(model, null, forceEmbed);
    }

    /**
     * Устанавливает активную модель и (опционально) активный endpoint.
     * Если endpoint == null — endpoint НЕ меняется.
     */
    public static void setActiveModel(String model, String endpoint, boolean forceEmbed) {
        if (model != null && !model.isBlank()) {
            String cleanModel = model.replaceAll("\\s*\\([\\d.]+\\s*[GMKT]B\\)$", "").trim();
            activeModel = cleanModel;
            String lower = activeModel.toLowerCase();
            embeddingMode = forceEmbed || lower.contains("embed") || lower.contains("bert");
            if (endpoint != null && !endpoint.isBlank()) {
                activeEndpointName = endpoint;
            }
            Log.info(LogSubsystem.RUNTIME, "Active model: " + activeModel
                    + " (endpoint=" + getActiveEndpointName()
                    + ", url=" + getActiveEndpointUrl()
                    + ", Embedding Mode: " + embeddingMode + ")");
        }
    }

    /** Явное переключение активного endpoint'а без смены модели. */
    public static void setActiveEndpointName(String endpoint) {
        if (endpoint == null || endpoint.isBlank()) return;
        activeEndpointName = endpoint;
        Log.info(LogSubsystem.RUNTIME, "Active endpoint: " + activeEndpointName
                + " (url=" + getActiveEndpointUrl() + ")");
    }

    public static void clearActiveEndpoint() {
        activeEndpointName = null;
        Log.info(LogSubsystem.RUNTIME, "Active endpoint reset to default (" + DEFAULT_ENDPOINT_NAME + ")");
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