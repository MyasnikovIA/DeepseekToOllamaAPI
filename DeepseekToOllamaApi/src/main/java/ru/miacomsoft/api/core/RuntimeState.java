package ru.miacomsoft.api.core;

import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Хранилище состояния времени выполнения.
 * Позволяет менять активную модель и режим эмбеддингов "на лету",
 * хранить макросы (см. MacroCommand), текущий рабочий каталог (cd:),
 * каталог последнего прочитанного файла (read:@) и токен отмены
 * выполняющегося fetch-оркестратора (см. FetchOrchestrator).
 *
 * Дополнительно: getEmbeddingModel()/setEmbeddingModel() — фасад над
 * MemoryService, чтобы команды (embed:, sys:, help:) могли читать/менять
 * модель embeddings без прямого импорта memory-пакета.
 */
public final class RuntimeState {

    private static volatile String activeModel = AppConfig.DEFAULT_MODEL;
    private static volatile boolean embeddingMode = false;

    private static final Map<String, String> macros = new ConcurrentHashMap<>();

    /** Текущий рабочий каталог для sh:/cd:/read:/readdir:/curl:. */
    private static volatile String workingDirectory = System.getProperty("user.dir", ".");

    /** Каталог последнего успешно прочитанного файла — база для read:@. */
    private static volatile String lastReadDirectory = null;

    /** Токен отмены fetch-оркестратора. */
    private static volatile long fetchCancelToken = 0L;

    private RuntimeState() {}

    // ============================================================
    //  Активная модель (chat)
    // ============================================================

    public static String getActiveModel() {
        return activeModel;
    }

    public static boolean isEmbeddingMode() {
        return embeddingMode;
    }

    public static void setActiveModel(String model) {
        setActiveModel(model, false);
    }

    public static void setActiveModel(String model, boolean forceEmbed) {
        if (model != null && !model.isBlank()) {
            // Очищаем от возможного суффикса размера (например, " (16.2 GB)")
            String cleanModel = model.replaceAll("\\s*\\([\\d.]+\\s*[GMKT]B\\)$", "").trim();

            activeModel = cleanModel;
            String lower = activeModel.toLowerCase();
            embeddingMode = forceEmbed || lower.contains("embed") || lower.contains("bert");

            Log.info(LogSubsystem.RUNTIME, "Active model: " + activeModel
                    + " (Embedding Mode: " + embeddingMode + ")");
        }
    }

    // ============================================================
    //  Модель embeddings (для RAG / MemoryService)
    // ============================================================

    /** Возвращает текущую модель embeddings (делегирует в MemoryService). */
    public static String getEmbeddingModel() {
        return MemoryService.getEmbeddingModel();
    }

    /** Переключает модель embeddings (делегирует в MemoryService). */
    public static void setEmbeddingModel(String model) {
        MemoryService.setEmbeddingModel(model);
    }

    // ============================================================
    //  Рабочий каталог
    // ============================================================

    public static String getWorkingDirectory() {
        return workingDirectory;
    }

    public static void setWorkingDirectory(String dir) {
        if (dir != null && !dir.isBlank()) {
            workingDirectory = dir;
            Log.info(LogSubsystem.RUNTIME, "Working directory: " + workingDirectory);
        }
    }

    // ============================================================
    //  Каталог последнего прочитанного файла (для read:@)
    // ============================================================

    public static String getLastReadDirectory() {
        return lastReadDirectory;
    }

    public static void setLastReadDirectory(String dir) {
        if (dir != null && !dir.isBlank()) {
            lastReadDirectory = dir;
            Log.info(LogSubsystem.RUNTIME, "Last read directory: " + lastReadDirectory);
        }
    }

    // ============================================================
    //  Отмена выполняющегося fetch-оркестратора
    // ============================================================

    public static long getFetchCancelToken() {
        return fetchCancelToken;
    }

    public static void requestFetchCancel() {
        fetchCancelToken++;
        Log.info(LogSubsystem.RUNTIME, "Fetch cancel requested (token=" + fetchCancelToken + ")");
    }

    // ============================================================
    //  Макросы
    // ============================================================

    public static Map<String, String> getMacros() {
        return Collections.unmodifiableMap(macros);
    }

    public static String getMacro(String name) {
        return name == null ? null : macros.get(name);
    }

    public static void setMacro(String name, String value) {
        if (name == null || name.isBlank()) return;
        if (value == null) value = "";
        String key = name.trim();
        macros.put(key, value);
        Log.info(LogSubsystem.RUNTIME, "Macro set: " + key + " = " + value);
    }

    public static String removeMacro(String name) {
        if (name == null) return null;
        String prev = macros.remove(name);
        if (prev != null) {
            Log.info(LogSubsystem.RUNTIME, "Macro removed: " + name);
        }
        return prev;
    }
}