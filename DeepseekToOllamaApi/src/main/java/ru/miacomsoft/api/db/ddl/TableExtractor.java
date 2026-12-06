package ru.miacomsoft.api.db.ddl;

import java.sql.*;
import java.util.*;

/**
 * Извлечение DDL таблиц из Oracle
 */
public class TableExtractor {

    public String extractTableDDL(Connection conn, String schema, String tableName) {
        StringBuilder ddl = new StringBuilder();

        try {
            // 1. Получаем колонки
            String columnsSql = "SELECT COLUMN_NAME, DATA_TYPE, DATA_LENGTH, DATA_PRECISION, DATA_SCALE, NULLABLE " +
                    "FROM ALL_TAB_COLUMNS WHERE OWNER = ? AND TABLE_NAME = ? ORDER BY COLUMN_ID";

            List<String> columns = new ArrayList<>();
            Map<String, String> columnComments = new LinkedHashMap<>();

            try (PreparedStatement pstmt = conn.prepareStatement(columnsSql)) {
                pstmt.setString(1, schema);
                pstmt.setString(2, tableName);
                pstmt.setQueryTimeout(30);
                try (ResultSet rs = pstmt.executeQuery()) {
                    while (rs.next()) {
                        String colName = rs.getString("COLUMN_NAME");
                        String dataType = rs.getString("DATA_TYPE");
                        int dataLength = rs.getInt("DATA_LENGTH");
                        int precision = rs.getInt("DATA_PRECISION");
                        int scale = rs.getInt("DATA_SCALE");
                        String nullable = rs.getString("NULLABLE");

                        StringBuilder colDef = new StringBuilder();
                        colDef.append("    ").append(colName).append(" ").append(dataType);

                        if ("VARCHAR2".equals(dataType) || "CHAR".equals(dataType)) {
                            colDef.append("(").append(dataLength).append(")");
                        } else if ("NUMBER".equals(dataType) && precision > 0) {
                            colDef.append("(").append(precision);
                            if (scale > 0) colDef.append(",").append(scale);
                            colDef.append(")");
                        }

                        if ("N".equals(nullable)) {
                            colDef.append(" NOT NULL");
                        }

                        columns.add(colDef.toString());
                    }
                }
            }

            if (columns.isEmpty()) {
                return null;
            }

            // 2. Получаем первичный ключ
            String pkSql = "SELECT cols.COLUMN_NAME FROM ALL_CONSTRAINTS cons " +
                    "JOIN ALL_CONS_COLUMNS cols ON cons.CONSTRAINT_NAME = cols.CONSTRAINT_NAME " +
                    "WHERE cons.OWNER = ? AND cons.CONSTRAINT_TYPE = 'P' AND cons.TABLE_NAME = ? " +
                    "ORDER BY cols.POSITION";
            List<String> pkColumns = new ArrayList<>();

            try (PreparedStatement pstmt = conn.prepareStatement(pkSql)) {
                pstmt.setString(1, schema);
                pstmt.setString(2, tableName);
                pstmt.setQueryTimeout(30);
                try (ResultSet rs = pstmt.executeQuery()) {
                    while (rs.next()) {
                        pkColumns.add(rs.getString("COLUMN_NAME"));
                    }
                }
            }

            // 3. Получаем комментарии к колонкам
            String commentsSql = "SELECT COLUMN_NAME, COMMENTS FROM ALL_COL_COMMENTS " +
                    "WHERE OWNER = ? AND TABLE_NAME = ? AND COMMENTS IS NOT NULL";

            try (PreparedStatement pstmt = conn.prepareStatement(commentsSql)) {
                pstmt.setString(1, schema);
                pstmt.setString(2, tableName);
                pstmt.setQueryTimeout(30);
                try (ResultSet rs = pstmt.executeQuery()) {
                    while (rs.next()) {
                        columnComments.put(rs.getString("COLUMN_NAME"), rs.getString("COMMENTS"));
                    }
                }
            }

            // 4. Собираем DDL
            ddl.append("CREATE TABLE ").append(tableName).append(" (\n");
            ddl.append(String.join(",\n", columns));

            if (!pkColumns.isEmpty()) {
                String pkName = "PK_" + tableName;
                if (pkName.length() > 30) {
                    pkName = "PK_" + tableName.substring(0, Math.min(26, tableName.length()));
                }
                ddl.append(",\n    CONSTRAINT ").append(pkName).append(" PRIMARY KEY (");
                ddl.append(String.join(", ", pkColumns));
                ddl.append(")");
            }

            ddl.append("\n);\n");

            // 5. Добавляем комментарии к колонкам
            if (!columnComments.isEmpty()) {
                ddl.append("\n-- Комментарии к колонкам:\n");
                for (Map.Entry<String, String> entry : columnComments.entrySet()) {
                    String comment = entry.getValue().replace("'", "''");
                    ddl.append("COMMENT ON COLUMN ").append(tableName).append(".").append(entry.getKey())
                            .append(" IS '").append(comment).append("';\n");
                }
            }

            // 6. Добавляем комментарий к таблице
            String tableCommentSql = "SELECT COMMENTS FROM ALL_TAB_COMMENTS " +
                    "WHERE OWNER = ? AND TABLE_NAME = ? AND COMMENTS IS NOT NULL";

            try (PreparedStatement pstmt = conn.prepareStatement(tableCommentSql)) {
                pstmt.setString(1, schema);
                pstmt.setString(2, tableName);
                pstmt.setQueryTimeout(30);
                try (ResultSet rs = pstmt.executeQuery()) {
                    if (rs.next()) {
                        String tableComment = rs.getString("COMMENTS").replace("'", "''");
                        ddl.append("\nCOMMENT ON TABLE ").append(tableName).append(" IS '")
                                .append(tableComment).append("';\n");
                    }
                }
            }

            return ddl.toString();

        } catch (SQLException e) {
            System.err.println("Ошибка получения DDL для " + tableName + ": " + e.getMessage());
            return null;
        }
    }
}