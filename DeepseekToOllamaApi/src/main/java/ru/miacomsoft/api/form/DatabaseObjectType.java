package ru.miacomsoft.api.form;

/**
 * Типы объектов базы данных и зависимостей формы
 */
public enum DatabaseObjectType {
    VIEW("Вьюха"),
    TABLE("Таблица"),
    PACKAGE_FUNCTION("Пакет/Функция"),
    CONSTANT("Константа"),
    SYSTEM_OPTION("Системная опция"),
    SUBFORM("SubForm"),
    JS_FORM("JS форма"),
    REPORT("Отчёт"),
    MODULE("Модуль"),
    UNKNOWN("Неизвестный");

    private final String displayName;

    DatabaseObjectType(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }

    public static DatabaseObjectType detectType(String objectName) {
        if (objectName == null || objectName.isEmpty()) {
            return UNKNOWN;
        }
        String upper = objectName.toUpperCase();
        if (upper.startsWith("D_V_")) {
            return VIEW;
        } else if (upper.startsWith("D_PKG_")) {
            return PACKAGE_FUNCTION;
        } else if (upper.startsWith("D_") && !upper.startsWith("D_V_") && !upper.startsWith("D_PKG_")) {
            return TABLE;
        } else if (upper.contains("D_PKG_CONSTANTS") || upper.contains("SEARCH_STR") ||
                upper.contains("SEARCH_NUM") || upper.contains("SEARCH_DATE")) {
            return CONSTANT;
        } else if (upper.contains("D_PKG_OPTIONS") || upper.contains("D_PKG_OPTION_SPECS")) {
            return SYSTEM_OPTION;
        }
        return UNKNOWN;
    }

    public boolean isDatabaseObject() {
        return this == VIEW || this == TABLE || this == PACKAGE_FUNCTION ||
                this == CONSTANT || this == SYSTEM_OPTION;
    }

    public boolean isFormDependency() {
        return this == SUBFORM || this == JS_FORM || this == REPORT || this == MODULE;
    }
}