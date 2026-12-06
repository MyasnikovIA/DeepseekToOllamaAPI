package ru.miacomsoft.api.db.ddl;

/**
 * Типы объектов базы данных, которые может обрабатывать приложение
 */
public enum DatabaseObjectType {
    VIEW("Вьюха"),
    TABLE("Таблица"),
    PACKAGE("Пакет"),
    FUNCTION("Функция"),
    UNKNOWN("Неизвестный");

    private final String displayName;

    DatabaseObjectType(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }

    /**
     * Определяет тип объекта по имени (префиксу)
     */
    public static DatabaseObjectType detectType(String objectName) {
        if (objectName == null || objectName.isEmpty()) {
            return UNKNOWN;
        }
        String upper = objectName.toUpperCase();
        if (upper.startsWith("D_V_")) {
            return VIEW;
        } else if (upper.startsWith("D_PKG_")) {
            return PACKAGE;
        } else if (upper.startsWith("D_F_") || upper.startsWith("F_")) {
            return FUNCTION;
        } else if (upper.startsWith("D_") && !upper.startsWith("D_V_") && !upper.startsWith("D_PKG_") && !upper.startsWith("D_F_")) {
            return TABLE;
        }
        return UNKNOWN;
    }
}