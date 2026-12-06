package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.db.DbConnectionInfo;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.db.ddl.DDLExtractor;
import ru.miacomsoft.api.db.ddl.DDLFormatter;
import ru.miacomsoft.api.db.ddl.ExtractionResult;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

/**
 * Команда "ddl:" — извлечение DDL объектов из базы данных.
 *
 * Формат ввода:
 *   ddl: <connection_name> <object1> <object2> ...
 *
 * Примеры:
 *   ddl: med2des D_V_LPU D_LPU
 *   ddl: med2des `D_V_LPU` `D_LPU`
 *   ddl: med2des D_PKG_DOCS
 *
 * Результат форматируется в Markdown и выводится в чат. LLM не вызывается.
 */
public class DdlCommand implements Command {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT).trim();
        return lower.equals("ddl") || lower.startsWith("ddl:");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
        int colonIdx = input.indexOf(':');
        String args = colonIdx >= 0 ? input.substring(colonIdx + 1).trim() : "";

        Http.setCors(ex);
        ex.getResponseHeaders().set("Content-Type", "text/event-stream; charset=utf-8");
        ex.getResponseHeaders().set("Cache-Control", "no-cache");
        ex.getResponseHeaders().set("Connection", "keep-alive");
        ex.getResponseHeaders().set("X-Accel-Buffering", "no");
        ex.sendResponseHeaders(200, 0);

        OutputStream os = ex.getResponseBody();
        SseWriter sse = new SseWriter(os);

        try {
            sse.startMessage("system");

            if (args.isEmpty()) {
                sse.textDelta("❌ Usage: `ddl:<connection_name> <object1> <object2> ...`\n" +
                        "Example: `ddl: med2des D_V_LPU D_LPU`\n");
                sse.finish("end_turn");
                return;
            }

            // Разбиваем аргументы по пробелам
            String[] parts = args.split("\\s+");
            String connName = parts[0];

            List<String> objectNames = new ArrayList<>();
            for (int i = 1; i < parts.length; i++) {
                // Очищаем от обратных кавычек и двойных кавычек
                String obj = parts[i].replace("`", "").replace("\"", "").trim();
                if (!obj.isEmpty()) {
                    objectNames.add(obj);
                }
            }

            if (objectNames.isEmpty()) {
                sse.textDelta("❌ Не указаны объекты для извлечения.\n" +
                        "Example: `ddl: med2des D_V_LPU D_LPU`\n");
                sse.finish("end_turn");
                return;
            }

            DbConnectionInfo info = DbRegistry.get(connName);
            if (info == null) {
                sse.textDelta("❌ Connection `" + connName + "` not found in registry.\n" +
                        "Use `db: list` to see available connections.\n");
                sse.finish("end_turn");
                return;
            }

            sse.textDelta("⏳ Извлечение DDL для " + objectNames.size() + " объект(ов) из `" + connName + "`...\n\n");

            // Открываем соединение
            Properties props = new Properties();
            if (!info.user.isEmpty()) props.setProperty("user", info.user);
            if (!info.password.isEmpty()) props.setProperty("password", info.password);
            props.setProperty("oracle.net.CONNECT_TIMEOUT", "10000");
            props.setProperty("oracle.jdbc.ReadTimeout", "60000");

            try (Connection conn = DriverManager.getConnection(info.url, props)) {
                // Схема = имя пользователя (для Oracle это стандартное поведение)
                String schema = info.user != null ? info.user.toUpperCase() : "";

                DDLExtractor extractor = new DDLExtractor();
                ExtractionResult result = extractor.extractDDL(conn, schema, objectNames);

                if (result.hasError()) {
                    sse.textDelta("❌ Ошибка извлечения: " + result.getError() + "\n");
                } else {
                    DDLFormatter formatter = new DDLFormatter();
                    String formatted = formatter.formatResult(result);
                    sse.textDelta(formatted);
                }

            } catch (SQLException e) {
                Log.error(LogSubsystem.CMD, "DDL connection failed: " + e.getMessage());
                sse.textDelta("❌ Ошибка подключения к БД: " + e.getMessage() + "\n");
            }

            sse.finish("end_turn");

        } catch (Exception e) {
            Log.error(LogSubsystem.CMD, "DDL command failed: " + e.getMessage());
            sse.fail("DDL command failed: " + e.getMessage());
        }
    }

    @Override
    public String getName() {
        return "ddl:<conn> <obj1> <obj2>";
    }

    @Override
    public String getDescription() {
        return "Extract DDL for database objects (views, packages, functions, tables). "
                + "Example: `ddl: med2des D_V_LPU D_LPU`. "
                + "The result is printed in the chat and does not invoke LLM.";
    }
}