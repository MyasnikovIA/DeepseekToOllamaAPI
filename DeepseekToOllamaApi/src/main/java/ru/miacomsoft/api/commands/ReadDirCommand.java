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
 * Команда "readdir:<path>" — прочитать ВСЕ текстовые файлы в каталоге
 * и добавить их содержимое (с метаданными) в контекст чата.
 *
 * Пути (как у ReadCommand):
 *   readdir:                     — текущий рабочий каталог (см. cd:)
 *   readdir:c:\games\            — абсолютный путь
 *   readdir:@../shared           — относительно последнего прочитанного файла
 *   readdir:"dir with spaces"    — путь с пробелами
 *
 * Формат блока:
 *   === DIRECTORY START: /abs/dir (N files) ===
 *   note: relative references inside each file resolve against that file's "dir".
 *         Use `read:@<relative-path>` to load them.
 *
 *   === FILE START: /abs/dir/A.java ===
 *   dir: /abs/dir
 *   ...
 *   --- content ---
 *   <content>
 *   === FILE END: /abs/dir/A.java ===
 *
 *   === FILE START: /abs/dir/B.txt ===
 *   ...
 *   === FILE END: /abs/dir/B.txt ===
 *
 *   === DIRECTORY END: /abs/dir ===
 *
 * Follow-up запрос — со второй строки.
 */
public class ReadDirCommand implements ContextExpander {

    private static final long MAX_TOTAL_BYTES = 2L * 1024 * 1024; // 2 MB
    private static final long MAX_PER_FILE_BYTES = 512L * 1024;   // 512 KB
    private static final int  MAX_FILES = 100;

    @Override
    public boolean matches(String input) {
        return input.toLowerCase(Locale.ROOT).startsWith("readdir:");
    }

    @Override
    public String expand(String input) throws IOException {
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
        try (Stream<Path> stream = Files.walk(dir, 1)) {
            stream.filter(Files::isRegularFile)
                    .filter(p -> allowAll || isInlineExt(p.getFileName().toString(), inlineExt))
                    .sorted(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .forEach(files::add);
        }

        if (files.isEmpty()) {
            throw new IOException("no text files in " + dir);
        }
        if (files.size() > MAX_FILES) {
            throw new IOException("too many files in directory: " + files.size()
                    + " (max " + MAX_FILES + ")");
        }

        // Каталог последнего прочитанного файла — этот каталог.
        RuntimeState.setLastReadDirectory(dir.toString());

        StringBuilder sb = new StringBuilder();
        sb.append("=== DIRECTORY START: ").append(dir)
                .append(" (").append(files.size()).append(" files) ===\n");
        sb.append("note: relative references inside each file resolve against that file's \"dir\". ")
                .append("Use `read:@<relative-path>` to load them ")
                .append("(e.g. `read:@../shared/util.h`).\n\n");

        long totalBytes = 0;
        for (Path f : files) {
            String name = f.getFileName().toString();
            Path parent = f.getParent();
            String fileDir = parent == null ? dir.toString() : parent.toString();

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

            // Метаданные — всегда.
            sb.append("=== FILE START: ").append(f).append(" ===\n");
            sb.append("dir: ").append(fileDir).append("\n");
            sb.append("file: ").append(name).append("\n");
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
        return "Read all text files in a directory (up to 100 files, 512 KB each, 2 MB total) "
                + "and inject them into the chat context. Each file block shows `dir:` so "
                + "relative references inside the file can be followed with `read:@<path>`. "
                + "Empty path = current working directory (see `cd:`).";
    }

    private static boolean isInlineExt(String name, Set<String> exts) {
        if (name == null || exts == null || exts.isEmpty()) return false;
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return false;
        return exts.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }
}