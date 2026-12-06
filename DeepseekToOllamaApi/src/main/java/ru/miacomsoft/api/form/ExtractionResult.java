package ru.miacomsoft.api.form;

import java.util.*;

/**
 * Результат извлечения объектов из формы
 */
public class ExtractionResult {
    private final List<FormObjectInfo> viewInfos = new ArrayList<>();
    private final List<FormObjectInfo> tableInfos = new ArrayList<>();
    private final List<FormObjectInfo> functionInfos = new ArrayList<>();
    private final List<FormObjectInfo> constantInfos = new ArrayList<>();
    private final List<FormObjectInfo> systemOptionInfos = new ArrayList<>();
    private final List<FormObjectInfo> subFormInfos = new ArrayList<>();
    private final List<FormObjectInfo> jsFormInfos = new ArrayList<>();
    private final List<FormObjectInfo> reportInfos = new ArrayList<>();
    private final List<FormObjectInfo> moduleInfos = new ArrayList<>();
    private final List<FormObjectInfo> unknownInfos = new ArrayList<>();

    private String formPath;
    private String error;

    // ==================== ДОБАВЛЕНИЕ ====================

    public void addViewInfo(FormObjectInfo info) { addUnique(viewInfos, info); }
    public void addTableInfo(FormObjectInfo info) { addUnique(tableInfos, info); }
    public void addFunctionInfo(FormObjectInfo info) { addUnique(functionInfos, info); }
    public void addConstantInfo(FormObjectInfo info) { addUnique(constantInfos, info); }
    public void addSystemOptionInfo(FormObjectInfo info) { addUnique(systemOptionInfos, info); }
    public void addSubFormInfo(FormObjectInfo info) { addUnique(subFormInfos, info); }
    public void addJsFormInfo(FormObjectInfo info) { addUnique(jsFormInfos, info); }
    public void addReportInfo(FormObjectInfo info) { addUnique(reportInfos, info); }
    public void addModuleInfo(FormObjectInfo info) { addUnique(moduleInfos, info); }
    public void addUnknownInfo(FormObjectInfo info) { addUnique(unknownInfos, info); }

    private void addUnique(List<FormObjectInfo> list, FormObjectInfo newInfo) {
        if (newInfo == null || newInfo.getName() == null) return;
        for (FormObjectInfo existing : list) {
            if (existing.getName().equalsIgnoreCase(newInfo.getName())) {
                existing.incrementOccurrence();
                return;
            }
        }
        list.add(newInfo);
    }

    // ==================== ГРУППИРОВКА ====================

    public List<FormObjectInfo> getAllDatabaseObjects() {
        List<FormObjectInfo> result = new ArrayList<>();
        result.addAll(viewInfos);
        result.addAll(tableInfos);
        result.addAll(functionInfos);
        result.addAll(constantInfos);
        result.addAll(systemOptionInfos);
        return result;
    }

    public List<FormObjectInfo> getAllFormDependencies() {
        List<FormObjectInfo> result = new ArrayList<>();
        result.addAll(subFormInfos);
        result.addAll(jsFormInfos);
        result.addAll(reportInfos);
        result.addAll(moduleInfos);
        return result;
    }

    public List<FormObjectInfo> getAllObjects() {
        List<FormObjectInfo> result = new ArrayList<>();
        result.addAll(getAllDatabaseObjects());
        result.addAll(getAllFormDependencies());
        result.addAll(unknownInfos);
        return result;
    }

    // ==================== СТАТИСТИКА И ФОРМАТИРОВАНИЕ ====================

    public int getTotalObjects() {
        return getAllObjects().size();
    }

    public String getStatistics() {
        return String.format(
                "вьюх=%d, таблиц=%d, функций=%d, констант=%d, опций=%d, субформ=%d, JS форм=%d, отчётов=%d, модулей=%d, неизвестных=%d",
                viewInfos.size(), tableInfos.size(), functionInfos.size(),
                constantInfos.size(), systemOptionInfos.size(),
                subFormInfos.size(), jsFormInfos.size(), reportInfos.size(), moduleInfos.size(),
                unknownInfos.size()
        );
    }

    public String formatAsMarkdown() {
        StringBuilder sb = new StringBuilder();
        sb.append("🔍 **РЕЗУЛЬТАТ АНАЛИЗА ФОРМЫ**");
        if (formPath != null && !formPath.isEmpty()) {
            sb.append(" `").append(formPath).append("`");
        }
        sb.append("\n\n");
        sb.append("📊 **Найдено:** ").append(getStatistics()).append("\n\n");

        appendGroup(sb, "📄 ВЬЮХИ (Views)", viewInfos);
        appendGroup(sb, "📋 ТАБЛИЦЫ (Tables)", tableInfos);
        appendGroup(sb, "⚙️ ПАКЕТЫ / ФУНКЦИИ", functionInfos);
        appendGroup(sb, "🔑 КОНСТАНТЫ", constantInfos);
        appendGroup(sb, "🔧 СИСТЕМНЫЕ ОПЦИИ", systemOptionInfos);
        appendGroup(sb, "🪟 СУБФОРМЫ (SubForms)", subFormInfos);
        appendGroup(sb, "🌐 JS ФОРМЫ", jsFormInfos);
        appendGroup(sb, "📑 ОТЧЁТЫ (Reports)", reportInfos);
        appendGroup(sb, "📦 МОДУЛИ (Modules)", moduleInfos);
        appendGroup(sb, "⚠️ НЕИЗВЕСТНЫЕ", unknownInfos);

        return sb.toString();
    }

    private void appendGroup(StringBuilder sb, String title, List<FormObjectInfo> list) {
        if (list.isEmpty()) return;
        sb.append("### ").append(title).append(" (").append(list.size()).append(")\n");
        List<FormObjectInfo> sorted = new ArrayList<>(list);
        sorted.sort(Comparator.comparing(FormObjectInfo::getName));
        for (FormObjectInfo info : sorted) {
            sb.append("- `").append(info.getName()).append("`");
            if (info.getOccurrenceCount() > 1) {
                sb.append(" *[x").append(info.getOccurrenceCount()).append("]*");
            }
            sb.append("\n");
        }
        sb.append("\n");
    }

    // ==================== ГЕТТЕРЫ ====================
    public List<FormObjectInfo> getViewInfos() { return viewInfos; }
    public List<FormObjectInfo> getTableInfos() { return tableInfos; }
    public List<FormObjectInfo> getFunctionInfos() { return functionInfos; }
    public List<FormObjectInfo> getConstantInfos() { return constantInfos; }
    public List<FormObjectInfo> getSystemOptionInfos() { return systemOptionInfos; }
    public List<FormObjectInfo> getSubFormInfos() { return subFormInfos; }
    public List<FormObjectInfo> getJsFormInfos() { return jsFormInfos; }
    public List<FormObjectInfo> getReportInfos() { return reportInfos; }
    public List<FormObjectInfo> getModuleInfos() { return moduleInfos; }
    public List<FormObjectInfo> getUnknownInfos() { return unknownInfos; }
    public String getFormPath() { return formPath; }
    public void setFormPath(String formPath) { this.formPath = formPath; }
    public String getError() { return error; }
    public void setError(String error) { this.error = error; }
    public boolean hasError() { return error != null && !error.isEmpty(); }
}