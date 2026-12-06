package ru.miacomsoft.api.db.ddl;

import java.util.*;

/**
 * Результат извлечения DDL
 */
public class ExtractionResult {
    private final List<DatabaseObjectInfo> viewInfos = new ArrayList<>();
    private final List<DatabaseObjectInfo> packageInfos = new ArrayList<>();
    private final List<DatabaseObjectInfo> functionInfos = new ArrayList<>();
    private final List<DatabaseObjectInfo> tableInfos = new ArrayList<>();
    private final Set<String> allTables = new LinkedHashSet<>();
    private long startTime;
    private long endTime;
    private String error;

    public void addViewInfo(DatabaseObjectInfo info) {
        viewInfos.add(info);
    }

    public void addPackageInfo(DatabaseObjectInfo info) {
        packageInfos.add(info);
    }

    public void addFunctionInfo(DatabaseObjectInfo info) {
        functionInfos.add(info);
    }

    public void addTableInfo(DatabaseObjectInfo info) {
        tableInfos.add(info);
    }

    public void addTable(String tableName) {
        if (tableName != null && !tableName.isEmpty()) {
            allTables.add(tableName.toUpperCase());
        }
    }

    public void addAllTables(Set<String> tables) {
        if (tables != null) {
            for (String table : tables) {
                addTable(table);
            }
        }
    }

    public List<DatabaseObjectInfo> getViewInfos() { return viewInfos; }
    public List<DatabaseObjectInfo> getPackageInfos() { return packageInfos; }
    public List<DatabaseObjectInfo> getFunctionInfos() { return functionInfos; }
    public List<DatabaseObjectInfo> getTableInfos() { return tableInfos; }
    public Set<String> getAllTables() { return allTables; }

    public long getStartTime() { return startTime; }
    public void setStartTime(long startTime) { this.startTime = startTime; }

    public long getEndTime() { return endTime; }
    public void setEndTime(long endTime) { this.endTime = endTime; }

    public long getElapsedMs() { return endTime - startTime; }

    public String getError() { return error; }
    public void setError(String error) { this.error = error; }
    public boolean hasError() { return error != null && !error.isEmpty(); }

    public int getTotalObjects() {
        return viewInfos.size() + packageInfos.size() + functionInfos.size() + tableInfos.size();
    }

    public int getFoundObjects() {
        int count = 0;
        for (DatabaseObjectInfo info : viewInfos) if (info.isFound()) count++;
        for (DatabaseObjectInfo info : packageInfos) if (info.isFound()) count++;
        for (DatabaseObjectInfo info : functionInfos) if (info.isFound()) count++;
        for (DatabaseObjectInfo info : tableInfos) if (info.isFound()) count++;
        return count;
    }

    public String getStatistics() {
        return String.format(
                "📊 Статистика: вьюх=%d, пакетов=%d, функций=%d, таблиц=%d, найдено=%d/%d, время=%d сек",
                viewInfos.size(), packageInfos.size(), functionInfos.size(), tableInfos.size(),
                getFoundObjects(), getTotalObjects(), getElapsedMs() / 1000
        );
    }
}