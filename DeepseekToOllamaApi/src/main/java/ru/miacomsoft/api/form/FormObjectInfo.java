package ru.miacomsoft.api.form;

import java.util.LinkedHashSet;
import java.util.Set;

/**
 * Информация об объекте, найденном в форме
 */
public class FormObjectInfo {
    private final String name;
    private final DatabaseObjectType type;
    private String source;
    private String context;
    private int occurrenceCount = 1;

    public FormObjectInfo(String name, DatabaseObjectType type, String source) {
        this.name = name;
        this.type = type;
        this.source = source;
    }

    public String getName() { return name; }
    public DatabaseObjectType getType() { return type; }
    public String getSource() { return source; }
    public String getContext() { return context; }
    public void setContext(String context) { this.context = context; }
    public int getOccurrenceCount() { return occurrenceCount; }
    public void incrementOccurrence() { this.occurrenceCount++; }

    @Override
    public String toString() {
        return name + " (" + type.getDisplayName() + ")";
    }
}