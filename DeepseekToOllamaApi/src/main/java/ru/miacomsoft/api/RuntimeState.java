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

    /** Макросы: имя → значение (обычно "команда: …", но может быть и просто текст). */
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

    /** Перегрузка для Main.java — автоопределение embedding-режима по имени модели. */
    public static void setActiveModel(String model) {
        setActiveModel(model, false);
    }

    public static void setActiveModel(String model, boolean forceEmbed) {
        if (model != null && !model.isBlank()) {
            activeModel = model.trim();
            String lower = activeModel.toLowerCase();
            embeddingMode = forceEmbed || lower.contains("embed") || lower.contains("bert");

            System.out.println("[Runtime] Active model: " + activeModel
                    + " (Embedding Mode: " + embeddingMode + ")");
        }
    }

    // ============================================================
    //  Макросы
    // ============================================================

    /** Read-only снимок всех макросов. */
    public static Map<String, String> getMacros() {
        return Collections.unmodifiableMap(macros);
    }

    /** null, если макрос не определён. */
    public static String getMacro(String name) {
        return name == null ? null : macros.get(name);
    }

    /** Создаёт или перезаписывает макрос. Пустые name/value игнорируются. */
    public static void setMacro(String name, String value) {
        if (name == null || name.isBlank()) return;
        if (value == null) value = "";
        String key = name.trim();
        macros.put(key, value);
        System.out.println("[Runtime] Macro set: " + key + " = " + value);
    }

    /** @return предыдущее значение или null. */
    public static String removeMacro(String name) {
        if (name == null) return null;
        String prev = macros.remove(name);
        if (prev != null) {
            System.out.println("[Runtime] Macro removed: " + name);
        }
        return prev;
    }
}