package ru.miacomsoft.api.db.ddl;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Информация об объекте базы данных (вьюха, таблица, пакет, функция)
 */
public class DatabaseObjectInfo {
    private final String name;
    private final DatabaseObjectType type;
    private String ddl;
    private Set<String> referencedTables = new LinkedHashSet<>();
    private boolean found = false;
    private String errorMessage;

    public DatabaseObjectInfo(String name, DatabaseObjectType type) {
        this.name = name;
        this.type = type;
    }

    public String getName() {
        return name;
    }

    public DatabaseObjectType getType() {
        return type;
    }

    public String getDdl() {
        return ddl;
    }

    public void setDdl(String ddl) {
        this.ddl = ddl;
    }

    public Set<String> getReferencedTables() {
        return referencedTables;
    }

    public void addReferencedTable(String table) {
        if (table != null && !table.isEmpty()) {
            this.referencedTables.add(table.toUpperCase());
        }
    }

    public void addAllReferencedTables(Set<String> tables) {
        if (tables != null) {
            for (String table : tables) {
                addReferencedTable(table);
            }
        }
    }

    public boolean isFound() {
        return found;
    }

    public void setFound(boolean found) {
        this.found = found;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public void setErrorMessage(String errorMessage) {
        this.errorMessage = errorMessage;
    }

    public boolean hasError() {
        return errorMessage != null && !errorMessage.isEmpty();
    }

    @Override
    public String toString() {
        return String.format("%s [%s] %s", name, type.getDisplayName(), found ? "✅" : "❌");
    }
}