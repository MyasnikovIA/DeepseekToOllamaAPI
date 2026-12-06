package ru.miacomsoft.api.utils;

import java.util.Locale;
import java.util.concurrent.atomic.AtomicReferenceArray;

/**
 * Лёгкий фасад над System.out с уровнями детальности и разделением по подсистемам.
 *
 *   OFF   — ничего не пишет
 *   ERROR — только ошибки
 *   WARN  — ошибки + предупреждения
 *   INFO  — + обычные события (по умолчанию)
 *   DEBUG — + отладочные сообщения
 *
 * По умолчанию все подсистемы в INFO — это ровно текущее поведение проекта.
 * Изменить уровни можно из чата командой "log:" (см. LogCommand) без рестарта.
 *
 * Потокобезопасен: уровни хранятся в AtomicReferenceArray.
 * Флаг isEnabled/isDebugEnabled позволяет обернуть дорогое построение строки:
 *
 *   if (Log.isDebugEnabled(LogSubsystem.MSG)) {
 *       Log.debug(LogSubsystem.MSG, "expensive: " + buildSomething());
 *   }
 */
public final class Log {

    /** Уровни перечислены в порядке возрастания детальности. */
    public enum Level {
        OFF, ERROR, WARN, INFO, DEBUG;

        /** null, если строка не соответствует ни одному уровню. */
        public static Level parse(String s) {
            if (s == null || s.isBlank()) return null;
            try {
                return Level.valueOf(s.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
    }

    private static final LogSubsystem[] SUBSYSTEMS = LogSubsystem.values();
    private static final AtomicReferenceArray<Level> LEVELS =
            new AtomicReferenceArray<>(SUBSYSTEMS.length);

    static {
        for (int i = 0; i < SUBSYSTEMS.length; i++) {
            LEVELS.set(i, Level.INFO);
        }
    }

    private Log() {}

    // ============================================================
    //  Управление уровнями
    // ============================================================

    public static Level getLevel(LogSubsystem s) {
        return s == null ? Level.OFF : LEVELS.get(s.ordinal());
    }

    public static void setLevel(LogSubsystem s, Level level) {
        if (s == null || level == null) return;
        LEVELS.set(s.ordinal(), level);
    }

    /** true, если INFO-сообщения для подсистемы сейчас видны. */
    public static boolean isEnabled(LogSubsystem s) {
        return s != null && LEVELS.get(s.ordinal()).ordinal() >= Level.INFO.ordinal();
    }

    /** true, если DEBUG-сообщения для подсистемы сейчас видны. */
    public static boolean isDebugEnabled(LogSubsystem s) {
        return s != null && LEVELS.get(s.ordinal()).ordinal() >= Level.DEBUG.ordinal();
    }

    public static void enableAll() {
        for (int i = 0; i < SUBSYSTEMS.length; i++) LEVELS.set(i, Level.INFO);
    }

    public static void disableAll() {
        for (int i = 0; i < SUBSYSTEMS.length; i++) LEVELS.set(i, Level.OFF);
    }

    /** Синоним enableAll(); используется командой "log: reset". */
    public static void resetAll() {
        enableAll();
    }

    // ============================================================
    //  Эмиссия
    // ============================================================

    public static void error(LogSubsystem s, String msg) {
        emit(s, Level.ERROR, msg);
    }

    public static void warn(LogSubsystem s, String msg) {
        emit(s, Level.WARN, msg);
    }

    public static void info(LogSubsystem s, String msg) {
        emit(s, Level.INFO, msg);
    }

    public static void debug(LogSubsystem s, String msg) {
        emit(s, Level.DEBUG, msg);
    }

    /**
     * Формат вывода:
     *   INFO  → [SUBSYS] message
     *   WARN  → [SUBSYS] [WARN] message
     *   ERROR → [SUBSYS] [ERROR] message
     *   DEBUG → [SUBSYS] [DEBUG] message
     *
     * INFO-формат совпадает с прежним System.out.println("[SUBSYS] …"),
     * поэтому при дефолтном уровне INFO визуально ничего не меняется.
     */
    private static void emit(LogSubsystem s, Level msgLevel, String msg) {
        if (s == null || msg == null) return;
        Level current = LEVELS.get(s.ordinal());
        if (current.ordinal() < msgLevel.ordinal()) return;
        if (msgLevel == Level.INFO) {
            System.out.println("[" + s + "] " + msg);
        } else {
            System.out.println("[" + s + "] [" + msgLevel + "] " + msg);
        }
    }
}