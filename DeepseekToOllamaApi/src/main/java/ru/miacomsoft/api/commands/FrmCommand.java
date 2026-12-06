package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.form.ExtractionResult;
import ru.miacomsoft.api.form.FormObjectInfo;
import ru.miacomsoft.api.form.FormParser;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.utils.Log;
import ru.miacomsoft.api.utils.LogSubsystem;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.*;
import java.util.stream.Stream;

/**
 * Команда "frm:" — загрузка и анализ XML-структуры форм T-MIS.
 *
 * Поддерживаемые форматы ввода:
 * 1. Вставка XML напрямую в тройных кавычках:
 *    frm: ```xml <div cmptype="Form">...</div> ```
 * 2. Одиночный файл формы:
 *    frm: C:/forms/visi_doctor.frm
 * 3. Путь к файлу в тройных кавычках (удобно для Windows путей с пробелами):
 *    frm: ```C:\AppServ\www\mis_MEDDEV\UserForms\HeaderHosp.frm```
 * 4. Каталог с формами (обработает все .frm, .dfrm и .xml файлы):
 *    frm: C:/forms/
 */
public class FrmCommand implements Command {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT).trim();
        return lower.equals("frm") || lower.startsWith("frm:");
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
                sse.textDelta("❌ Usage:\n" +
                        "- `frm: ```xml <div...>...</div> ``` ` (прямой XML)\n" +
                        "- `frm: C:/forms/file.frm` (одиночный файл)\n" +
                        "- `frm: ```C:\\path\\to\\file.frm``` ` (путь в тройных кавычках)\n" +
                        "- `frm: C:/forms/` (каталог с формами)\n");
                sse.finish("end_turn");
                return;
            }

            Map<String, String> formsToProcess = new LinkedHashMap<>();

            // Проверяем, обернут ли ввод в тройные кавычки
            boolean isQuoted = args.startsWith("```");
            String cleanArgs = args;

            if (isQuoted) {
                // Убираем тройные кавычки и возможный тег ```xml
                cleanArgs = args.replaceAll("^```(?:xml)?\\s*", "").replaceAll("\\s*```$", "").trim();
            }

            // Если это не похоже на XML (нет тегов < >), то это путь к файлу/каталогу
            if (!cleanArgs.contains("<") && !cleanArgs.contains(">")) {
                Path path = Paths.get(cleanArgs);
                processPath(path, formsToProcess, sse);
            } else {
                // Это XML-контент
                formsToProcess.put("inline_xml", cleanArgs);
            }

            if (formsToProcess.isEmpty()) {
                sse.finish("end_turn");
                return;
            }

            sse.textDelta("⏳ Анализ " + formsToProcess.size() + " формы(форм)...\n\n");

            FormParser parser = new FormParser();
            Set<String> uniqueDbObjects = new LinkedHashSet<>();

            int count = 0;
            for (Map.Entry<String, String> entry : formsToProcess.entrySet()) {
                count++;
                String formName = entry.getKey();
                String content = entry.getValue();

                if (formsToProcess.size() > 1) {
                    sse.textDelta("### 📄 Форма " + count + "/" + formsToProcess.size() + ": `" + formName + "`\n\n");
                }

                ExtractionResult result = parser.parseForm(content);
                sse.textDelta(result.formatAsMarkdown());

                for (FormObjectInfo info : result.getAllDatabaseObjects()) {
                    uniqueDbObjects.add(info.getName());
                }
                sse.textDelta("\n---\n\n");
            }

            // Генерация готовой команды ddl:
            if (!uniqueDbObjects.isEmpty()) {
                String lastConn = RuntimeState.getLastDbConnection();
                if (lastConn == null || lastConn.isEmpty()) {
                    lastConn = "<connection_name>";
                }

                List<String> sortedObjects = new ArrayList<>(uniqueDbObjects);
                Collections.sort(sortedObjects);

                sse.textDelta("💡 **Как получить DDL для найденных объектов:**\n");
                sse.textDelta("На основе анализа формы были найдены следующие объекты БД. ");
                sse.textDelta("Вы можете скопировать эту команду и выполнить её для получения DDL:\n\n");

                sse.textDelta("```text\n");
                sse.textDelta("ddl: " + lastConn + " " + String.join(" ", sortedObjects) + "\n");
                sse.textDelta("```\n\n");

                if (lastConn.equals("<connection_name>")) {
                    sse.textDelta("*(Замените `<connection_name>` на имя вашего подключения, например: `ddl: med2des " + String.join(" ", sortedObjects) + "`)*\n");
                }
            }

            sse.finish("end_turn");

        } catch (Exception e) {
            Log.error(LogSubsystem.MSG, "FrmCommand failed: " + e.getMessage());
            sse.fail("Frm command failed: " + e.getMessage());
        }
    }

    /**
     * Обрабатывает путь к файлу или каталогу.
     */
    private void processPath(Path path, Map<String, String> formsToProcess, SseWriter sse) throws IOException {
        if (!Files.exists(path)) {
            sse.textDelta("❌ Path not found: `" + path.toAbsolutePath() + "`\n");
            return;
        }

        if (Files.isDirectory(path)) {
            try (Stream<Path> stream = Files.list(path)) {
                stream.filter(Files::isRegularFile)
                        .filter(p -> {
                            String name = p.getFileName().toString().toLowerCase();
                            return name.endsWith(".frm") || name.endsWith(".dfrm") || name.endsWith(".xml");
                        })
                        .forEach(p -> {
                            try {
                                formsToProcess.put(p.getFileName().toString(), Files.readString(p, StandardCharsets.UTF_8));
                            } catch (IOException e) {
                                Log.warn(LogSubsystem.MSG, "Failed to read " + p + ": " + e.getMessage());
                            }
                        });
            }
            if (formsToProcess.isEmpty()) {
                sse.textDelta("❌ В каталоге `" + path.toAbsolutePath() + "` не найдено файлов `.frm`, `.dfrm` или `.xml`.\n");
            }
        } else {
            formsToProcess.put(path.getFileName().toString(), Files.readString(path, StandardCharsets.UTF_8));
        }
    }
    
    @Override
    public String getName() {
        return "frm:<xml|file|dir>";
    }

    @Override
    public String getDescription() {
        return "Analyze T-MIS forms (.frm, .dfrm, .xml) or raw XML content. "
                + "Extracts SQL objects (tables, views, packages, constants) and form dependencies. "
                + "Generates a ready-to-use `ddl:` command for the extracted database objects.";
    }
}