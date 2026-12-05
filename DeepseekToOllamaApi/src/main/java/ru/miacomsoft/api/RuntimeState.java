package ru.miacomsoft.api;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Хранилище состояния времени выполнения.
 * Позволяет менять активную модель и режим эмбеддингов "на лету",
 * а также хранить пользовательские макросы (см. MacroCommand).
 */
public final class RuntimeState {

    private static volatile String activeModel = AppConfig.DEFAULT_MODEL;
    private static volatile boolean embeddingMode = false;

    private static final Map<String, String> macros = new ConcurrentHashMap<>();

    private RuntimeState() {}

    // ============================================================
    //  Активная модель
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
            activeModel = model.trim();
            String lower = activeModel.toLowerCase();
            embeddingMode = forceEmbed || lower.contains("embed") || lower.contains("bert");

            Log.info(LogSubsystem.RUNTIME, "Active model: " + activeModel
                    + " (Embedding Mode: " + embeddingMode + ")");
        }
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