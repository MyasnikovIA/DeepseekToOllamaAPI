package ru.miacomsoft.api.commands;

import com.sun.net.httpserver.HttpExchange;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.core.FileRegistry;
import ru.miacomsoft.api.utils.Http;
import ru.miacomsoft.api.utils.SseWriter;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;

/**
 * Команда "file:" — управление in-memory FileRegistry.
 *
 *   file:                — синоним "file: list"
 *   file: list           — таблица всех файлов
 *   file: info <id>      — подробности одного файла
 *   file: delete <id>    — удалить файл
 *   file: stats          — занято / лимит / количество
 *
 * Использует только публичные API FileRegistry и AppConfig,
 * поэтому спокойно живёт в подпакете commands.
 */
public class FileCommand implements Command {

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("file:")
                || lower.equals("file")
                || lower.startsWith("file: ");
    }

    @Override
    public void execute(HttpExchange ex, String input) throws IOException {
        // После "file:" может быть: пусто, "list", "stats", "info <id>", "delete <id>".
        String args = input.length() > 5 ? input.substring(5).trim() : "";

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

            String lowerArgs = args.toLowerCase(Locale.ROOT);
            if (args.isEmpty() || lowerArgs.equals("list")) {
                sse.textDelta(buildListText());
            } else if (lowerArgs.equals("stats")) {
                sse.textDelta(buildStatsText());
            } else if (lowerArgs.startsWith("info")) {
                String id = args.substring(4).trim();
                sse.textDelta(buildInfoText(id));
            } else if (lowerArgs.startsWith("delete")) {
                String id = args.substring(6).trim();
                sse.textDelta(buildDeleteText(id));
            } else {
                sse.textDelta("❌ Unknown subcommand. Try:\n"
                        + "- `file: list`\n"
                        + "- `file: stats`\n"
                        + "- `file: info <id>`\n"
                        + "- `file: delete <id>`\n");
            }

            sse.finish("end_turn");
        } catch (Exception e) {
            sse.fail("File command failed: " + e.getMessage());
        }
    }

    @Override
    public String getName() {
        return "file: <subcommand>";
    }

    @Override
    public String getDescription() {
        return "Manage in-memory file registry: `file: list`, `file: stats`, `file: info <id>`, `file: delete <id>`.";
    }

    // ============================================================
    //  Подкоманды
    // ============================================================

    private String buildListText() {
        List<FileRegistry.Entry> files = FileRegistry.list();
        if (files.isEmpty()) {
            return "*(file registry is empty)*\n";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("**Stored files:** ").append(files.size()).append("\n\n");
        sb.append("| id | name | mime | size |\n");
        sb.append("|---|---|---|---|\n");
        for (FileRegistry.Entry e : files) {
            sb.append("| `").append(e.id).append("` ")
                    .append("| ").append(e.name)
                    .append(" | ").append(e.mimeType)
                    .append(" | ").append(formatSize(e.sizeBytes)).append(" |\n");
        }
        sb.append("\nUse `file: info <id>` for details, `file: delete <id>` to remove.\n");
        return sb.toString();
    }

    private String buildInfoText(String id) {
        if (id.isEmpty()) {
            return "❌ Usage: `file: info <id>`\n";
        }
        FileRegistry.FileData f = FileRegistry.get(id);
        if (f == null) {
            return "❌ File not found: `" + id + "`\n";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("**File details**\n\n");
        sb.append("- id: `").append(id).append("`\n");
        sb.append("- name: `").append(f.name).append("`\n");
        sb.append("- mime: `").append(f.mimeType).append("`\n");
        sb.append("- size: ").append(formatSize(f.sizeBytes)).append("\n");
        sb.append("- base64 length: ").append(f.dataBase64.length()).append(" chars\n");
        return sb.toString();
    }

    private String buildDeleteText(String id) {
        if (id.isEmpty()) {
            return "❌ Usage: `file: delete <id>`\n";
        }
        FileRegistry.FileData f = FileRegistry.remove(id);
        if (f == null) {
            return "❌ File not found: `" + id + "`\n";
        }
        long freed = f.sizeBytes;
        return "✅ Deleted `" + id + "` (" + f.name + ", freed "
                + formatSize(freed) + ").\n"
                + "Total now: " + formatSize(FileRegistry.getTotalBytes()) + " / "
                + formatSize(AppConfig.current().maxFileStorageBytes) + ".\n";
    }

    private String buildStatsText() {
        long used = FileRegistry.getTotalBytes();
        long limit = AppConfig.current().maxFileStorageBytes;
        double pct = limit > 0 ? (100.0 * used / limit) : 0.0;

        StringBuilder sb = new StringBuilder();
        sb.append("**File registry stats**\n\n");
        sb.append("- files: ").append(FileRegistry.size()).append("\n");
        sb.append("- used: ").append(formatSize(used)).append("\n");
        sb.append("- limit: ").append(formatSize(limit)).append("\n");
        sb.append("- usage: ").append(String.format(Locale.ROOT, "%.1f%%", pct)).append("\n");
        if (pct >= 80.0) {
            sb.append("\n⚠️ Storage usage is above 80%. Consider `file: delete <id>`.\n");
        }
        return sb.toString();
    }

    private static String formatSize(long bytes) {
        if (bytes <= 0) return "0 B";
        double kb = bytes / 1024.0;
        if (kb < 1.0) return bytes + " B";
        double mb = kb / 1024.0;
        if (mb < 1.0) return String.format(Locale.ROOT, "%.1f KB", kb);
        return String.format(Locale.ROOT, "%.2f MB", mb);
    }
}