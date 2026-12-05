package ru.miacomsoft.api.commands;

import ru.miacomsoft.api.AppConfig;
import ru.miacomsoft.api.CommandExecutor;
import ru.miacomsoft.api.RuntimeState;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Команда "show:<path>" — прочитать текстовый файл (или листинг каталога)
 * В ДИАЛОГ: пользователь видит содержимое в ответе, LLM получает
 * структурированный блок в историю для последующих ответов.
 *
 * Отличие от "read:" / "readdir:":
 *   - read:/readdir: — контент идёт ТОЛЬКО в LLM (в «хранилище»), пользователь
 *     видит лишь строку "✅ Got N chars";
 *   - show: — контент стримится пользователю И записывается в историю LLM
 *     как обычное сообщение. Пользователь видит то же, что и модель, а
 *     прочитанное учитывается во всех дальнейших ответах.
 *
 * Форма:
 *   show:Main.java                 — относительно рабочего каталога (cd:)
 *   show:c:\games\cfg.ini          — абсолютный путь
 *   show:@../config/settings.xml   — относительно каталога последнего чтения
 *   show:src                       — листинг каталога (файлы с размерами)
 *   show:Main.java
 *   Объясни этот код               ← follow-up со второй строки
 *
 * Ограничения:
 *   - файл: 512 KB;
 *   - каталог: до 500 файлов (только листинг, без содержимого).
 *
 * Формат блока (для LLM):
 *   === SHOW START (FILE) ===
 *   path: /abs/file.java
 *   dir: /abs
 *   size: 4287 bytes
 *   lines: 132
 *   mtime: <ISO>
 *   --- content ---
 *   <content>
 *   === SHOW END ===
 *
 *   === SHOW START (DIR) ===
 *   path: /abs/dir
 *   entries: N
 *   --- listing ---
 *   - Main.java (4287 bytes)
 *   - Util.java (1120 bytes)
 *   === SHOW END ===
 */
public class ShowCommand implements ContextExpander {

    private static final long MAX_FILE_BYTES = 512L * 1024;
    private static final int  MAX_LIST_ENTRIES = 500;

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("show")
                || lower.equals("show:")
                || lower.startsWith("show:");
    }

    @Override
    public boolean visibleToUser() {
        return true;
    }

    @Override
    public String expand(String input) throws IOException {
        return readAndBuild(input, null);
    }

    @Override
    public String expandAndDisplay(String input, CommandExecutor.OutputCallback sink) throws IOException {
        if (sink == null) return expand(input);
        return readAndBuild(input, sink);
    }

    // ============================================================
    //  Внутренняя логика
    // ============================================================

    private String readAndBuild(String input, CommandExecutor.OutputCallback sink) throws IOException {
        String raw = extractPath(input);
        if (raw.isEmpty()) {
            throw new IOException("usage: `show:<path>` "
                    + "(resolved against working directory; use `@…` to follow the last read file).");
        }

        Path p;
        try {
            p = ReadCommand.resolvePath(raw);
        } catch (Exception e) {
            throw new IOException("cannot resolve path `" + raw + "`: " + e.getMessage());
        }

        if (!Files.exists(p)) {
            throw new IOException("not found: " + p);
        }

        if (Files.isRegularFile(p)) {
            return showFile(p, sink);
        }
        if (Files.isDirectory(p)) {
            return showDir(p, sink);
        }
        throw new IOException("unsupported path type (not a file, not a directory): " + p);
    }

    private String extractPath(String input) {
        int colonIdx = input.indexOf(':');
        String raw = colonIdx >= 0 ? input.substring(colonIdx + 1) : "";
        int nl = raw.indexOf('\n');
        raw = (nl >= 0 ? raw.substring(0, nl) : raw).trim();
        if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            raw = raw.substring(1, raw.length() - 1);
        }
        return raw;
    }

    private String showFile(Path p, CommandExecutor.OutputCallback sink) throws IOException {
        long size;
        try {
            size = Files.size(p);
        } catch (IOException e) {
            throw new IOException("cannot stat file: " + e.getMessage());
        }
        if (size > MAX_FILE_BYTES) {
            throw new IOException("file too large: " + size + " bytes (max " + MAX_FILE_BYTES + ")");
        }

        String content;
        try {
            content = Files.readString(p, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IOException("cannot read file: " + e.getMessage());
        }

        long lines = content.lines().count();
        Instant mtime;
        try {
            mtime = Files.getLastModifiedTime(p).toInstant();
        } catch (IOException e) {
            mtime = null;
        }

        Path parent = p.getParent();
        String dir = parent == null ? "." : parent.toString();

        // Обновляем базу для `@`-путей — как и read:.
        RuntimeState.setLastReadDirectory(dir);

        if (sink != null) {
            sink.onOutput("📄 `" + p + "` (" + size + " bytes, " + lines + " lines)\n");
            sink.onOutput("```\n");
            sink.onOutput(content);
            if (!content.endsWith("\n")) sink.onOutput("\n");
            sink.onOutput("```\n");
        }

        StringBuilder sb = new StringBuilder();
        sb.append("=== SHOW START (FILE) ===\n");
        sb.append("path: ").append(p).append("\n");
        sb.append("dir: ").append(dir).append("\n");
        sb.append("size: ").append(size).append(" bytes\n");
        sb.append("lines: ").append(lines).append("\n");
        sb.append("mtime: ").append(mtime == null ? "?" : mtime).append("\n");
        sb.append("encoding: UTF-8\n");
        sb.append("--- content ---\n");
        sb.append(content);
        if (!content.endsWith("\n")) sb.append("\n");
        sb.append("=== SHOW END ===\n");
        return sb.toString();
    }

    private String showDir(Path dir, CommandExecutor.OutputCallback sink) throws IOException {
        Set<String> inlineExt = AppConfig.current().inlineExtensions;
        boolean allowAll = inlineExt != null && inlineExt.contains("*");

        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(dir, 1)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> allowAll || isInlineExt(p.getFileName().toString(), inlineExt))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .forEach(files::add);
        }

        if (files.size() > MAX_LIST_ENTRIES) {
            throw new IOException("too many files: " + files.size()
                    + " (max " + MAX_LIST_ENTRIES + ")");
        }

        RuntimeState.setLastReadDirectory(dir.toString());

        if (sink != null) {
            sink.onOutput("📁 `" + dir + "` (" + files.size() + " file(s))\n");
            if (files.isEmpty()) {
                sink.onOutput("*(empty directory)*\n");
            } else {
                for (Path f : files) {
                    long sz = safeSize(f);
                    sink.onOutput("- " + f.getFileName() + " (" + sz + " bytes)\n");
                }
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("=== SHOW START (DIR) ===\n");
        sb.append("path: ").append(dir).append("\n");
        sb.append("entries: ").append(files.size()).append("\n");
        sb.append("note: use `show:<dir>/<file>` to display a single file's content.\n");
        sb.append("--- listing ---\n");
        if (files.isEmpty()) {
            sb.append("(empty)\n");
        } else {
            for (Path f : files) {
                long sz = safeSize(f);
                sb.append("- ").append(f.getFileName()).append(" (").append(sz).append(" bytes)\n");
            }
        }
        sb.append("=== SHOW END ===\n");
        return sb.toString();
    }

    private static long safeSize(Path f) {
        try { return Files.size(f); } catch (IOException e) { return -1L; }
    }

    private static boolean isInlineExt(String name, Set<String> exts) {
        if (name == null || exts == null || exts.isEmpty()) return false;
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return false;
        return exts.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    @Override
    public String getName() {
        return "show:<path>";
    }

    @Override
    public String getDescription() {
        return "Read a text file (or list a directory) INTO THE DIALOG: its content streams to "
                + "the chat in real time AND is recorded into the LLM history as a "
                + "`=== SHOW START/END ===` block, so future answers account for it. "
                + "Unlike `read:` (context only) and `sh:` (terminal only). "
                + "Path resolves like `read:`; `@…` follows the last read file."
                + " Follow-up question may go on the second line.";
    }
}