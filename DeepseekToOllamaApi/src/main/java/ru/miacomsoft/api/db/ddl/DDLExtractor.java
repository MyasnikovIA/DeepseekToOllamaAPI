package ru.miacomsoft.api.db.ddl;

import java.sql.*;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Извлечение DDL объектов базы данных
 */
public class DDLExtractor {
    private final TableExtractor tableExtractor = new TableExtractor();
    private volatile boolean cancelled = false;

    // Паттерны для извлечения таблиц из DDL
    private static final Pattern FROM_PATTERN = Pattern.compile("\\bFROM\\s+([A-Za-z0-9_]+)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern JOIN_PATTERN = Pattern.compile("\\bJOIN\\s+([A-Za-z0-9_]+)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern INTO_PATTERN = Pattern.compile("\\bINTO\\s+([A-Za-z0-9_]+)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern UPDATE_PATTERN = Pattern.compile("\\bUPDATE\\s+([A-Za-z0-9_]+)\\b", Pattern.CASE_INSENSITIVE);

    // Исключаемые системные объекты
    private static final Set<String> EXCLUDED_OBJECTS = Set.of(
            "DUAL", "USER", "ALL_USERS", "USER_TABLES", "ALL_TABLES",
            "ALL_VIEWS", "ALL_SOURCE", "ALL_DEPENDENCIES", "ALL_CONSTRAINTS",
            "ALL_CONS_COLUMNS", "ALL_IND_COLUMNS", "ALL_INDEXES", "ALL_TAB_COLUMNS",
            "ALL_COL_COMMENTS", "ALL_TAB_COMMENTS", "PG_CLASS", "PG_NAMESPACE",
            "PG_PROC", "PG_DEPEND", "INFORMATION_SCHEMA",
            "SYSDATE", "TO_DATE", "TO_CHAR", "TRUNC", "NVL", "COALESCE",
            "ROW_NUMBER", "RANK", "DENSE_RANK", "LAG", "LEAD",
            "SELECT", "FROM", "WHERE", "JOIN", "LEFT", "RIGHT", "INNER", "OUTER",
            "ON", "AND", "OR", "NOT", "IN", "EXISTS", "AS", "BY", "ORDER", "GROUP",
            "HAVING", "UNION", "INTERSECT", "MINUS", "WITH", "RECURSIVE",
            "D_PKG_TOOLS", "D_PKG_STD", "D_PKG_NUM_TOOLS", "D_PKG_DAT_TOOLS",
            "D_PKG_STR_TOOLS", "D_PKG_CONSTANTS", "D_PKG_OPTIONS", "D_PKG_OPTION_SPECS",
            "D_PKG_MSG", "D_PKG_CONVERT", "D_PKG_CHARSET", "D_PKG_BLOB_BUFFER",
            "D_PKG_CLOB_BUFFER", "D_PKG_COMPOSITION_METHOD", "D_PKG_BROKER",
            "D_PKG_VERSIONS", "D_PKG_UNITLIST", "D_PKG_UNITPROPS",
            "D_PKG_SHOW_METHOD", "D_PKG_EMPLOYERS", "D_PKG_AGENT_CONTACTS"
    );

    public void cancel() {
        this.cancelled = true;
    }

    /**
     * Извлечение DDL для списка объектов
     */
    public ExtractionResult extractDDL(Connection conn, String schema, List<String> objectNames) {
        ExtractionResult result = new ExtractionResult();
        result.setStartTime(System.currentTimeMillis());

        if (cancelled) {
            result.setError("Операция отменена");
            return result;
        }

        if (objectNames == null || objectNames.isEmpty()) {
            result.setError("Список объектов пуст");
            return result;
        }

        try {
            String dbSchema = (schema == null || schema.isEmpty()) ? "" : schema.toUpperCase();

            // Удаление дубликатов
            Set<String> uniqueInputObjects = new LinkedHashSet<>();
            for (String name : objectNames) {
                String trimmed = name.trim();
                if (!trimmed.isEmpty()) {
                    uniqueInputObjects.add(trimmed);
                }
            }

            // Обработка пакетов с точкой (D_PKG_DOCS.GET_DATA -> D_PKG_DOCS)
            Set<String> processedObjects = new LinkedHashSet<>();
            for (String objectName : uniqueInputObjects) {
                String upperName = objectName.toUpperCase();
                if (upperName.startsWith("D_PKG_") && objectName.contains(".")) {
                    processedObjects.add(objectName.substring(0, objectName.indexOf(".")));
                } else {
                    processedObjects.add(objectName);
                }
            }

            // Разделяем входные объекты по типам
            Set<String> inputFunctions = new LinkedHashSet<>();
            Set<String> inputPackages = new LinkedHashSet<>();
            Set<String> inputViews = new LinkedHashSet<>();
            Set<String> inputTables = new LinkedHashSet<>();
            Set<String> inputUnknown = new LinkedHashSet<>();

            for (String objectName : processedObjects) {
                DatabaseObjectType type = DatabaseObjectType.detectType(objectName);
                switch (type) {
                    case FUNCTION: inputFunctions.add(objectName); break;
                    case PACKAGE: inputPackages.add(objectName); break;
                    case VIEW: inputViews.add(objectName); break;
                    case TABLE: inputTables.add(objectName); break;
                    default: inputUnknown.add(objectName); break;
                }
            }

            Set<String> discoveredViews = new LinkedHashSet<>();
            Set<String> discoveredTables = new LinkedHashSet<>();

            // ЭТАП 1: ОБРАБОТКА ФУНКЦИЙ
            for (String funcName : inputFunctions) {
                if (cancelled) { result.setError("Отменено"); return result; }
                DatabaseObjectInfo info = new DatabaseObjectInfo(funcName, DatabaseObjectType.FUNCTION);
                extractFunction(conn, dbSchema, info, result);
                if (info.isFound()) {
                    for (String table : info.getReferencedTables()) {
                        if (table.startsWith("D_V_")) discoveredViews.add(table);
                        else if (isValidTable(table)) discoveredTables.add(table);
                    }
                }
            }

            // ЭТАП 2: ОБРАБОТКА ПАКЕТОВ
            for (String pkgName : inputPackages) {
                if (cancelled) { result.setError("Отменено"); return result; }
                DatabaseObjectInfo info = new DatabaseObjectInfo(pkgName, DatabaseObjectType.PACKAGE);
                extractPackage(conn, dbSchema, info, result);
                if (info.isFound()) {
                    for (String table : info.getReferencedTables()) {
                        if (table.startsWith("D_V_")) discoveredViews.add(table);
                        else if (isValidTable(table)) discoveredTables.add(table);
                    }
                }
            }

            // ЭТАП 3: ОБРАБОТКА ВЬЮХ (С ДОБАВЛЕННОЙ ЛОГИКОЙ _BASE)
            Set<String> allViews = new LinkedHashSet<>();
            allViews.addAll(inputViews);
            allViews.addAll(discoveredViews);

            Set<String> baseViewsToAdd = new LinkedHashSet<>();
            for (String viewName : new LinkedHashSet<>(allViews)) {
                if (cancelled) { result.setError("Отменено"); return result; }
                String baseViewName = findBaseView(conn, dbSchema, viewName);
                if (baseViewName != null) baseViewsToAdd.add(baseViewName);
            }
            allViews.addAll(baseViewsToAdd);

            for (String viewName : allViews) {
                if (cancelled) { result.setError("Отменено"); return result; }
                DatabaseObjectInfo info = new DatabaseObjectInfo(viewName, DatabaseObjectType.VIEW);
                extractView(conn, dbSchema, info, result);
                if (info.isFound()) {
                    for (String table : info.getReferencedTables()) {
                        if (isValidTable(table)) discoveredTables.add(table);
                    }
                }
            }

            // ЭТАП 4: ОБРАБОТКА ТАБЛИЦ
            Set<String> allTables = new LinkedHashSet<>();
            allTables.addAll(inputTables);
            allTables.addAll(discoveredTables);

            Set<String> validTables = new LinkedHashSet<>();
            for (String tableName : allTables) {
                if (isValidTable(tableName)) validTables.add(tableName);
            }

            List<String> sortedTables = new ArrayList<>(validTables);
            Collections.sort(sortedTables);

            for (String tableName : sortedTables) {
                if (cancelled) { result.setError("Отменено"); return result; }
                DatabaseObjectInfo info = new DatabaseObjectInfo(tableName, DatabaseObjectType.TABLE);
                extractTable(conn, dbSchema, info, result);
            }

            // ЭТАП 5: НЕИЗВЕСТНЫЕ ОБЪЕКТЫ
            for (String unknownName : inputUnknown) {
                DatabaseObjectInfo info = new DatabaseObjectInfo(unknownName, DatabaseObjectType.UNKNOWN);
                info.setFound(false);
                info.setErrorMessage("Неизвестный тип объекта");
                result.addViewInfo(info);
            }

            result.setEndTime(System.currentTimeMillis());

        } catch (Exception e) {
            result.setError("Ошибка: " + e.getMessage());
            e.printStackTrace();
        }

        return result;
    }

    private String findBaseView(Connection conn, String schema, String viewName) {
        String upperName = viewName.toUpperCase();
        if (upperName.endsWith("_BASE")) return null;
        String baseViewName = upperName + "_BASE";

        String sql = "SELECT VIEW_NAME FROM ALL_VIEWS WHERE OWNER = ? AND VIEW_NAME = ?";
        try (PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, schema);
            pstmt.setString(2, baseViewName);
            pstmt.setQueryTimeout(10);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) return baseViewName;
            }
        } catch (SQLException e) { /* Игнорируем */ }
        return null;
    }

    private void extractView(Connection conn, String schema, DatabaseObjectInfo info, ExtractionResult result) {
        String sql = "SELECT TEXT FROM ALL_VIEWS WHERE OWNER = ? AND VIEW_NAME = ?";
        try (PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, schema);
            pstmt.setString(2, info.getName().toUpperCase());
            pstmt.setQueryTimeout(30);
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    String text = rs.getString("TEXT");
                    if (text != null) {
                        info.setDdl("-- Oracle View: " + info.getName() + "\n" + text);
                        info.setFound(true);
                        Set<String> tables = extractTablesFromDDL(text);
                        info.addAllReferencedTables(tables);
                        result.addAllTables(tables);
                    }
                } else {
                    info.setFound(false);
                    info.setErrorMessage("Вьюха не найдена");
                }
            }
        } catch (SQLException e) {
            info.setFound(false);
            info.setErrorMessage("Ошибка SQL: " + e.getMessage());
        }
        result.addViewInfo(info);
    }

    private void extractPackage(Connection conn, String schema, DatabaseObjectInfo info, ExtractionResult result) {
        String packageName = info.getName().toUpperCase();
        StringBuilder fullDDL = new StringBuilder();

        String specSql = "SELECT TEXT FROM ALL_SOURCE WHERE OWNER = ? AND TYPE = 'PACKAGE' AND NAME = ? ORDER BY LINE";
        try (PreparedStatement pstmt = conn.prepareStatement(specSql)) {
            pstmt.setString(1, schema);
            pstmt.setString(2, packageName);
            pstmt.setQueryTimeout(60);
            boolean hasSpec = false;
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) {
                    hasSpec = true;
                    fullDDL.append(rs.getString("TEXT"));
                }
            }

            if (!hasSpec && packageName.startsWith("D_PKG_")) {
                String altName = packageName.substring(6);
                try (PreparedStatement pstmt2 = conn.prepareStatement(specSql)) {
                    pstmt2.setString(1, schema);
                    pstmt2.setString(2, altName);
                    try (ResultSet rs2 = pstmt2.executeQuery()) {
                        while (rs2.next()) {
                            hasSpec = true;
                            fullDDL.append(rs2.getString("TEXT"));
                        }
                    }
                }
            }

            if (hasSpec) {
                String bodySql = "SELECT TEXT FROM ALL_SOURCE WHERE OWNER = ? AND TYPE = 'PACKAGE BODY' AND NAME = ? ORDER BY LINE";
                try (PreparedStatement pstmt2 = conn.prepareStatement(bodySql)) {
                    pstmt2.setString(1, schema);
                    pstmt2.setString(2, packageName);
                    try (ResultSet rs2 = pstmt2.executeQuery()) {
                        StringBuilder body = new StringBuilder();
                        while (rs2.next()) body.append(rs2.getString("TEXT"));
                        if (body.length() > 0) {
                            fullDDL.append("\n\n-- ===== PACKAGE BODY =====\n");
                            fullDDL.append(body);
                        }
                    }
                }
                info.setDdl("-- Oracle Package: " + packageName + "\n" + fullDDL);
                info.setFound(true);
                Set<String> tables = extractTablesFromDDL(fullDDL.toString());
                info.addAllReferencedTables(tables);
                result.addAllTables(tables);
            } else {
                info.setFound(false);
                info.setErrorMessage("Пакет не найден");
            }
        } catch (SQLException e) {
            info.setFound(false);
            info.setErrorMessage("Ошибка SQL: " + e.getMessage());
        }
        result.addPackageInfo(info);
    }

    private void extractFunction(Connection conn, String schema, DatabaseObjectInfo info, ExtractionResult result) {
        String functionName = info.getName().toUpperCase();
        String cleanName = functionName.startsWith("D_F_") ? functionName.substring(4) : functionName;

        String sql = "SELECT TEXT FROM ALL_SOURCE WHERE OWNER = ? AND TYPE = 'FUNCTION' AND NAME = ? ORDER BY LINE";
        try (PreparedStatement pstmt = conn.prepareStatement(sql)) {
            pstmt.setString(1, schema);
            pstmt.setString(2, cleanName);
            pstmt.setQueryTimeout(60);
            StringBuilder body = new StringBuilder();
            try (ResultSet rs = pstmt.executeQuery()) {
                while (rs.next()) body.append(rs.getString("TEXT"));
            }

            if (body.length() > 0) {
                info.setDdl("-- Oracle Function: " + functionName + "\n" + body);
                info.setFound(true);
                Set<String> tables = extractTablesFromDDL(body.toString());
                info.addAllReferencedTables(tables);
                result.addAllTables(tables);
            } else {
                // Пробуем как PROCEDURE
                sql = "SELECT TEXT FROM ALL_SOURCE WHERE OWNER = ? AND TYPE = 'PROCEDURE' AND NAME = ? ORDER BY LINE";
                try (PreparedStatement pstmt2 = conn.prepareStatement(sql)) {
                    pstmt2.setString(1, schema);
                    pstmt2.setString(2, cleanName);
                    StringBuilder body2 = new StringBuilder();
                    try (ResultSet rs2 = pstmt2.executeQuery()) {
                        while (rs2.next()) body2.append(rs2.getString("TEXT"));
                    }
                    if (body2.length() > 0) {
                        info.setDdl("-- Oracle Procedure: " + functionName + "\n" + body2);
                        info.setFound(true);
                        Set<String> tables = extractTablesFromDDL(body2.toString());
                        info.addAllReferencedTables(tables);
                        result.addAllTables(tables);
                    } else {
                        info.setFound(false);
                        info.setErrorMessage("Функция/процедура не найдена");
                    }
                }
            }
        } catch (SQLException e) {
            info.setFound(false);
            info.setErrorMessage("Ошибка SQL: " + e.getMessage());
        }
        result.addFunctionInfo(info);
    }

    private void extractTable(Connection conn, String schema, DatabaseObjectInfo info, ExtractionResult result) {
        String ddl = tableExtractor.extractTableDDL(conn, schema, info.getName().toUpperCase());
        if (ddl != null) {
            info.setDdl(ddl);
            info.setFound(true);
        } else {
            info.setFound(false);
            info.setErrorMessage("Таблица не найдена");
        }
        result.addTableInfo(info);
    }

    private Set<String> extractTablesFromDDL(String ddl) {
        Set<String> tables = new LinkedHashSet<>();
        if (ddl == null) return tables;

        String upperDdl = ddl.toUpperCase();

        Matcher fromMatcher = FROM_PATTERN.matcher(upperDdl);
        while (fromMatcher.find()) {
            String table = fromMatcher.group(1);
            if (isValidTable(table) || table.startsWith("D_V_")) tables.add(table);
        }

        Matcher joinMatcher = JOIN_PATTERN.matcher(upperDdl);
        while (joinMatcher.find()) {
            String table = joinMatcher.group(1);
            if (isValidTable(table) || table.startsWith("D_V_")) tables.add(table);
        }

        Matcher intoMatcher = INTO_PATTERN.matcher(upperDdl);
        while (intoMatcher.find()) {
            String table = intoMatcher.group(1);
            if (isValidTable(table) || table.startsWith("D_V_")) tables.add(table);
        }

        Matcher updateMatcher = UPDATE_PATTERN.matcher(upperDdl);
        while (updateMatcher.find()) {
            String table = updateMatcher.group(1);
            if (isValidTable(table) || table.startsWith("D_V_")) tables.add(table);
        }

        return tables;
    }

    private boolean isValidTable(String tableName) {
        if (tableName == null || tableName.isEmpty()) return false;
        String upper = tableName.toUpperCase();
        if (EXCLUDED_OBJECTS.contains(upper)) return false;
        if (upper.startsWith("D_V_")) return false;
        if (upper.startsWith("D_PKG_")) return false;
        if (upper.startsWith("D_F_")) return false;
        return upper.startsWith("D_");
    }
}