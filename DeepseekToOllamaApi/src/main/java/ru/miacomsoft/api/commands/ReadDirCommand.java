package ru.miacomsoft.api.commands;

import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.core.RuntimeState;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Команда "readdir:<path>" — прочитать ВСЕ текстовые файлы в каталоге (рекурсивно).
 * ОГРАНИЧЕНИЯ СНЯТЫ (зависит только от RAM и контекста LLM).
 */
public class ReadDirCommand implements ContextExpander {

    // Ограничения сняты (установлены максимальные значения)
    private static final long MAX_TOTAL_BYTES = Long.MAX_VALUE;
    private static final long MAX_PER_FILE_BYTES = Long.MAX_VALUE;
    private static final int  MAX_FILES = Integer.MAX_VALUE;

    private static final int UI_DISPLAY_LIMIT = 50; // Сколько файлов максимум показывать в чате

    @Override
    public boolean matches(String input) {
        return input.toLowerCase(Locale.ROOT).startsWith("readdir:");
    }

    @Override
    public boolean visibleToUser() {
        return true;
    }

    @Override
    public String expand(String input) throws IOException {
        return runAndBuild(input, null);
    }

    @Override
    public String expandAndDisplay(String input, CommandExecutor.OutputCallback sink) throws IOException {
        if (sink == null) return expand(input);
        return runAndBuild(input, sink);
    }

    private String runAndBuild(String input, CommandExecutor.OutputCallback sink) throws IOException {
        String raw = input.substring(8).trim();

        int nl = raw.indexOf('\n');
        if (nl >= 0) raw = raw.substring(0, nl).trim();

        if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            raw = raw.substring(1, raw.length() - 1);
        }

        Path dir = raw.isEmpty()
                ? Paths.get(RuntimeState.getWorkingDirectory())
                : ReadCommand.resolvePath(raw);

        if (!Files.exists(dir)) {
            throw new IOException("directory not found: " + dir);
        }
        if (!Files.isDirectory(dir)) {
            throw new IOException("not a directory: " + dir);
        }

        Set<String> inlineExt = AppConfig.current().inlineExtensions;
        boolean allowAll = inlineExt != null && inlineExt.contains("*");

        List<Path> files = new ArrayList<>();
        try (Stream<Path> stream = Files.walk(dir)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> allowAll || isInlineExt(p.getFileName().toString(), inlineExt))
                    .sorted(Comparator.comparing(p -> p.toString().toLowerCase(Locale.ROOT)))
                    .forEach(files::add);
        }

        if (files.isEmpty()) {
            throw new IOException("no text files in " + dir + " (recursively)");
        }

        if (files.size() > MAX_FILES) {
            throw new IOException("too many files in directory tree: " + files.size() + " (max " + MAX_FILES + ").");
        }

        RuntimeState.setLastReadDirectory(dir.toString());

        // Выводим список загруженных файлов в чат
        if (sink != null) {
            sink.onOutput("📁 **Loaded files from** `" + dir + "` *(recursive)*:\n");
            long totalSize = 0;
            int displayed = 0;

            for (Path f : files) {
                String relPath = dir.relativize(f).toString().replace('\\', '/');
                long sz = safeSize(f);
                totalSize += sz;

                // Ограничиваем вывод в UI, чтобы не повесить браузер
                if (displayed < UI_DISPLAY_LIMIT) {
                    sink.onOutput("- `" + relPath + "` (" + formatSize(sz) + ")\n");
                    displayed++;
                }
            }

            if (files.size() > UI_DISPLAY_LIMIT) {
                sink.onOutput("- *... and " + (files.size() - UI_DISPLAY_LIMIT) + " more files*\n");
            }

            sink.onOutput("\n📊 **Total:** " + files.size() + " file(s), " + formatSize(totalSize) + "\n\n");
        }

        StringBuilder sb = new StringBuilder();
        sb.append("=== DIRECTORY START: ").append(dir)
                .append(" (").append(files.size()).append(" files, recursive) ===\n");
        sb.append("note: relative references inside each file resolve against that file's \"dir\". ")
                .append("Use `read:@<relative-path>` to load them ")
                .append("(e.g. `read:@../shared/util.h`).\n\n");

        long totalBytes = 0;
        for (Path f : files) {
            String name = f.getFileName().toString();
            Path parent = f.getParent();
            String fileDir = parent == null ? dir.toString() : parent.toString();
            String relPath = dir.relativize(f).toString().replace('\\', '/');

            long size;
            try {
                size = Files.size(f);
            } catch (IOException e) {
                sb.append("=== FILE START: ").append(f).append(" ===\n");
                sb.append("dir: ").append(fileDir).append("\n");
                sb.append("file: ").append(name).append("\n");
                sb.append("STAT ERROR: ").append(e.getMessage()).append("\n");
                sb.append("=== FILE END: ").append(f).append(" ===\n\n");
                continue;
            }

            Instant mtime;
            try {
                mtime = Files.getLastModifiedTime(f).toInstant();
            } catch (IOException e) {
                mtime = null;
            }

            sb.append("=== FILE START: ").append(f).append(" ===\n");
            sb.append("dir: ").append(fileDir).append("\n");
            sb.append("file: ").append(name).append("\n");
            if (!name.equals(relPath)) {
                sb.append("relative_path: ").append(relPath).append("\n");
            }
            sb.append("size: ").append(size).append(" bytes\n");

            if (size > MAX_PER_FILE_BYTES) {
                sb.append("mtime: ").append(mtime == null ? "?" : mtime).append("\n");
                sb.append("SKIPPED: file exceeds ").append(MAX_PER_FILE_BYTES)
                        .append(" bytes — use `read:` to load it explicitly\n");
                sb.append("=== FILE END: ").append(f).append(" ===\n\n");
                continue;
            }

            if (totalBytes + size > MAX_TOTAL_BYTES) {
                sb.append("mtime: ").append(mtime == null ? "?" : mtime).append("\n");
                sb.append("SKIPPED: total directory size limit ")
                        .append(MAX_TOTAL_BYTES)
                        .append(" bytes reached — use `read:` to load it explicitly\n");
                sb.append("=== FILE END: ").append(f).append(" ===\n\n");
                continue;
            }

            String content;
            try {
                content = Files.readString(f, StandardCharsets.UTF_8);
            } catch (IOException e) {
                sb.append("mtime: ").append(mtime == null ? "?" : mtime).append("\n");
                sb.append("READ ERROR: ").append(e.getMessage()).append("\n");
                sb.append("=== FILE END: ").append(f).append(" ===\n\n");
                continue;
            }

            totalBytes += size;
            long lines = content.lines().count();

            sb.append("lines: ").append(lines).append("\n");
            sb.append("mtime: ").append(mtime == null ? "?" : mtime).append("\n");
            sb.append("--- content ---\n");
            sb.append(content);
            if (!content.endsWith("\n")) sb.append("\n");
            sb.append("=== FILE END: ").append(f).append(" ===\n\n");
        }

        sb.append("=== DIRECTORY END: ").append(dir).append(" ===\n");
        return sb.toString();
    }

    @Override
    public String getName() {
        return "readdir:<path>";
    }

    @Override
    public String getDescription() {
        return "Read all text files in a directory RECURSIVELY and inject them into the chat context. "
                + "Shows the list of loaded files and total size in the chat. "
                + "Empty path = current working directory (see `cd:`).";
    }

    private static long safeSize(Path f) {
        try { return Files.size(f); } catch (IOException e) { return -1L; }
    }

    private static String formatSize(long bytes) {
        if (bytes <= 0) return "0 B";
        double kb = bytes / 1024.0;
        if (kb < 1.0) return bytes + " B";
        double mb = kb / 1024.0;
        if (mb < 1.0) return String.format(Locale.ROOT, "%.1f KB", kb);
        return String.format(Locale.ROOT, "%.2f MB", mb);
    }

    private static boolean isInlineExt(String name, Set<String> exts) {
        if (name == null || exts == null || exts.isEmpty()) return false;
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return false;
        return exts.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }
}