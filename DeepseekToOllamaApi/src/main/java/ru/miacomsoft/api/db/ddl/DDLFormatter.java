package ru.miacomsoft.api.db.ddl;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Форматирование результатов извлечения DDL для вывода в чат
 */
public class DDLFormatter {

    public String formatResult(ExtractionResult result) {
        if (result == null) {
            return "❌ Результат не получен";
        }

        if (result.hasError()) {
            return "❌ Ошибка: " + result.getError();
        }

        StringBuilder sb = new StringBuilder();

        // ===== ЗАГОЛОВОК =====
        sb.append("🔍 **РЕЗУЛЬТАТ ИЗВЛЕЧЕНИЯ DDL**\n\n");
        sb.append("  Время: ").append(new java.util.Date()).append("\n");
        sb.append("  ").append(result.getStatistics()).append("\n\n");

        // ===== СТАТИСТИКА =====
        int totalObjects = result.getViewInfos().size() +
                result.getPackageInfos().size() +
                result.getFunctionInfos().size() +
                result.getTableInfos().size();
        sb.append("📊 **УНИКАЛЬНЫЕ ОБЪЕКТЫ:**\n");
        sb.append("- Всего уникальных объектов: ").append(totalObjects).append("\n");
        sb.append("- Из них найдено: ").append(result.getFoundObjects()).append("\n");
        sb.append("- Из них не найдено: ").append(totalObjects - result.getFoundObjects()).append("\n\n");

        long baseViewsCount = result.getViewInfos().stream()
                .filter(info -> info.getName().toUpperCase().endsWith("_BASE"))
                .count();
        if (baseViewsCount > 0) {
            sb.append("- Из них базовых вьюх (_BASE): ").append(baseViewsCount).append("\n\n");
        }

        // ===== 1. ВЬЮХИ =====
        if (!result.getViewInfos().isEmpty()) {
            sb.append("📄 **1. ВЬЮХИ** (").append(result.getViewInfos().size()).append(" уникальных)\n");
            List<DatabaseObjectInfo> sortedViews = new ArrayList<>(result.getViewInfos());
            sortedViews.sort((a, b) -> {
                boolean aBase = a.getName().toUpperCase().endsWith("_BASE");
                boolean bBase = b.getName().toUpperCase().endsWith("_BASE");
                if (aBase && !bBase) return 1;
                if (!aBase && bBase) return -1;
                return a.getName().compareTo(b.getName());
            });

            for (DatabaseObjectInfo info : sortedViews) {
                sb.append(formatObjectInfo(info));
            }
            sb.append("\n");
        }

        // ===== 2. ПАКЕТЫ =====
        if (!result.getPackageInfos().isEmpty()) {
            sb.append("📦 **2. ПАКЕТЫ** (").append(result.getPackageInfos().size()).append(" уникальных)\n");
            for (DatabaseObjectInfo info : result.getPackageInfos()) {
                sb.append(formatObjectInfo(info));
            }
            sb.append("\n");
        }

        // ===== 3. ФУНКЦИИ =====
        if (!result.getFunctionInfos().isEmpty()) {
            sb.append("🔧 **3. ФУНКЦИИ** (").append(result.getFunctionInfos().size()).append(" уникальных)\n");
            for (DatabaseObjectInfo info : result.getFunctionInfos()) {
                sb.append(formatObjectInfo(info));
            }
            sb.append("\n");
        }

        // ===== 4. ТАБЛИЦЫ =====
        if (!result.getTableInfos().isEmpty()) {
            sb.append("📋 **4. ТАБЛИЦЫ** (").append(result.getTableInfos().size()).append(" уникальных)\n");
            for (DatabaseObjectInfo info : result.getTableInfos()) {
                sb.append(formatObjectInfo(info));
            }
            sb.append("\n");
        }

        // ===== 5. СПИСОК ВСЕХ ТАБЛИЦ =====
        if (!result.getAllTables().isEmpty()) {
            sb.append("📊 **5. УНИКАЛЬНЫЙ СПИСОК ВСЕХ ТАБЛИЦ**\n");
            List<String> sortedTables = new ArrayList<>(result.getAllTables());
            Collections.sort(sortedTables);

            int count = 0;
            for (String table : sortedTables) {
                if (table.startsWith("D_") && !table.startsWith("D_V_") && !table.startsWith("D_PKG_") && !table.startsWith("D_F_")) {
                    count++;
                    sb.append("  ").append(count).append(". ").append(table).append("\n");
                }
            }
            if (count == 0) {
                sb.append("  ⚠️ Нет таблиц с префиксом D_\n");
            }
            sb.append("\n");
        }

        // ===== 6. СПИСОК БАЗОВЫХ ВЬЮХ =====
        List<String> baseViews = new ArrayList<>();
        for (DatabaseObjectInfo info : result.getViewInfos()) {
            if (info.isFound() && info.getName().toUpperCase().endsWith("_BASE")) {
                baseViews.add(info.getName());
            }
        }
        if (!baseViews.isEmpty()) {
            sb.append("📌 **6. НАЙДЕННЫЕ БАЗОВЫЕ ВЬЮХИ (_BASE)**\n");
            Collections.sort(baseViews);
            for (int i = 0; i < baseViews.size(); i++) {
                sb.append("  ").append(i + 1).append(". ").append(baseViews.get(i)).append("\n");
            }
            sb.append("\n");
        }

        // ===== ИТОГИ =====
        sb.append("---\n");
        sb.append("✅ **ГОТОВО!** ").append(result.getStatistics()).append("\n");

        return sb.toString();
    }

    private String formatObjectInfo(DatabaseObjectInfo info) {
        StringBuilder sb = new StringBuilder();

        String status = info.isFound() ? "✅" : "❌";
        String typeDisplay = info.getType().getDisplayName().toUpperCase();

        String baseMarker = "";
        if (info.getType() == DatabaseObjectType.VIEW
                && info.getName().toUpperCase().endsWith("_BASE")) {
            baseMarker = " [БАЗОВАЯ]";
        }

        sb.append("\n### ").append(typeDisplay).append(": ").append(info.getName())
                .append(baseMarker).append(" ").append(status).append("\n");

        if (info.hasError()) {
            sb.append("> ❌ ").append(info.getErrorMessage()).append("\n");
        }

        if (info.getDdl() != null && !info.getDdl().isEmpty()) {
            sb.append("```sql\n").append(info.getDdl()).append("\n```\n");
        }

        if (info.isFound() && !info.getReferencedTables().isEmpty()) {
            sb.append("*Используемые таблицы:* `").append(info.getReferencedTables()).append("`\n");
        }

        return sb.toString();
    }
}