package ru.miacomsoft.api.form;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Извлекает SQL-объекты из текста формы
 */
public class SqlObjectExtractor {

    private static final Pattern CDATA_PATTERN = Pattern.compile("<!\\[CDATA\\[(.*?)\\]\\]>", Pattern.DOTALL);
    private static final Pattern VIEW_PATTERN = Pattern.compile("\\b(D_V_[A-Z0-9_]+)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern TABLE_PATTERN = Pattern.compile("\\b(D_[A-Z][A-Z0-9_]*)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern PACKAGE_FUNCTION_PATTERN = Pattern.compile("\\b(D_PKG_[A-Z0-9_]+\\.[A-Z0-9_]+)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern PACKAGE_PATTERN = Pattern.compile("\\b(D_PKG_[A-Z0-9_]+)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern CONSTANT_PATTERN = Pattern.compile("D_PKG_CONSTANTS\\.SEARCH_(?:STR|NUM|DATE)\\s*\\(\\s*(?:psCONST_CODE\\s*=>\\s*)?'([^']+)'", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern SYSTEM_OPTION_PATTERN = Pattern.compile("D_PKG_OPTIONS\\.GET\\s*\\(\\s*(?:psSO_CODE\\s*=>\\s*)?'([^']+)'", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);
    private static final Pattern SYSTEM_OPTION_SPEC_PATTERN = Pattern.compile("D_PKG_OPTION_SPECS\\.GET\\s*\\(\\s*(?:psSO_CODE\\s*=>\\s*)?'([^']+)'", Pattern.DOTALL | Pattern.CASE_INSENSITIVE);

    private static final Pattern FROM_PATTERN = Pattern.compile("\\bFROM\\s+([A-Za-z0-9_]+)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern JOIN_PATTERN = Pattern.compile("\\bJOIN\\s+([A-Za-z0-9_]+)\\b", Pattern.CASE_INSENSITIVE);

    private static final Set<String> EXCLUDED_OBJECTS = Set.of(
            "DUAL", "USER", "ALL_USERS", "USER_TABLES", "ALL_TABLES",
            "ALL_VIEWS", "ALL_SOURCE", "ALL_DEPENDENCIES", "ALL_CONSTRAINTS",
            "ALL_CONS_COLUMNS", "ALL_IND_COLUMNS", "ALL_INDEXES", "ALL_TAB_COLUMNS",
            "ALL_COL_COMMENTS", "ALL_TAB_COMMENTS", "PG_CLASS", "PG_NAMESPACE",
            "SYSDATE", "TO_DATE", "TO_CHAR", "TRUNC", "NVL", "COALESCE"
    );

    public void extractObjects(String content, ExtractionResult result) {
        if (content == null || content.isEmpty()) return;

        Matcher cdataMatcher = CDATA_PATTERN.matcher(content);
        while (cdataMatcher.find()) {
            String cdataContent = cdataMatcher.group(1);
            if (cdataContent != null && !cdataContent.trim().isEmpty()) {
                extractFromSqlContent(cdataContent, result);
            }
        }
        extractFromSqlContent(content, result);
    }

    private void extractFromSqlContent(String sqlContent, ExtractionResult result) {
        if (sqlContent == null || sqlContent.isEmpty()) return;

        // Извлекаем вьюхи
        Matcher viewMatcher = VIEW_PATTERN.matcher(sqlContent);
        while (viewMatcher.find()) {
            String name = viewMatcher.group(1).toUpperCase();
            if (!isExcluded(name)) result.addViewInfo(new FormObjectInfo(name, DatabaseObjectType.VIEW, "SQL"));
        }

        // Извлекаем функции пакетов
        Matcher funcMatcher = PACKAGE_FUNCTION_PATTERN.matcher(sqlContent);
        while (funcMatcher.find()) {
            String name = funcMatcher.group(1).toUpperCase();
            if (!isExcluded(name)) result.addFunctionInfo(new FormObjectInfo(name, DatabaseObjectType.PACKAGE_FUNCTION, "SQL"));
        }

        // Извлекаем константы
        Matcher constMatcher = CONSTANT_PATTERN.matcher(sqlContent);
        while (constMatcher.find()) {
            String name = constMatcher.group(1);
            if (!name.isEmpty()) result.addConstantInfo(new FormObjectInfo(name, DatabaseObjectType.CONSTANT, "SQL"));
        }

        // Извлекаем опции
        Matcher optMatcher = SYSTEM_OPTION_PATTERN.matcher(sqlContent);
        while (optMatcher.find()) {
            String name = optMatcher.group(1);
            if (!name.isEmpty()) result.addSystemOptionInfo(new FormObjectInfo(name, DatabaseObjectType.SYSTEM_OPTION, "SQL"));
        }
        Matcher optSpecMatcher = SYSTEM_OPTION_SPEC_PATTERN.matcher(sqlContent);
        while (optSpecMatcher.find()) {
            String name = optSpecMatcher.group(1);
            if (!name.isEmpty()) result.addSystemOptionInfo(new FormObjectInfo(name, DatabaseObjectType.SYSTEM_OPTION, "SQL"));
        }

        // Извлекаем таблицы из контекста FROM / JOIN
        Matcher fromMatcher = FROM_PATTERN.matcher(sqlContent);
        while (fromMatcher.find()) {
            String name = fromMatcher.group(1).toUpperCase();
            if (isValidTable(name)) result.addTableInfo(new FormObjectInfo(name, DatabaseObjectType.TABLE, "SQL"));
        }

        Matcher joinMatcher = JOIN_PATTERN.matcher(sqlContent);
        while (joinMatcher.find()) {
            String name = joinMatcher.group(1).toUpperCase();
            if (isValidTable(name)) result.addTableInfo(new FormObjectInfo(name, DatabaseObjectType.TABLE, "SQL"));
        }
    }

    private boolean isValidTable(String name) {
        return name.startsWith("D_") && !name.startsWith("D_V_") && !name.startsWith("D_PKG_") && !isExcluded(name);
    }

    private boolean isExcluded(String name) {
        return EXCLUDED_OBJECTS.contains(name);
    }
}