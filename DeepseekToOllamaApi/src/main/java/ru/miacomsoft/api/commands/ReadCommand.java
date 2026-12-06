package ru.miacomsoft.api.commands;

import ru.miacomsoft.api.core.RuntimeState;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.Instant;
import java.util.Locale;

/**
 * Команда "read:<path>" — прочитать текстовый файл и добавить его
 * в контекст чата для LLM.
 *
 * Формы пути:
 *   read:file.txt               — относительно рабочего каталога (см. cd:)
 *   read:c:\games\cfg.ini       — абсолютный путь (Windows)
 *   read:/home/user/a.txt       — абсолютный путь (Unix)
 *   read:"file with spaces.txt" — кавычки для путей с пробелами
 *   read:@../config/x.xml       — относительно каталога последнего прочитанного
 *                                  файла (RuntimeState.getLastReadDirectory()).
 *                                  Если предыдущего чтения не было — от рабочего каталога.
 *
 * Формат блока в контексте:
 *
 *   === FILE START: /abs/path/file.ext ===
 *   dir: /abs/path
 *   file: file.ext
 *   size: N bytes
 *   lines: N
 *   mtime: <ISO>
 *   encoding: UTF-8
 *   note: relative references inside this file resolve against "dir". To load
 *         them, use `read:@<relative-path>` (e.g. `read:@../shared/util.h`).
 *   --- content ---
 *   <content>
 *   === FILE END: /abs/path/file.ext ===
 *
 * Follow-up запрос — со ВТОРОЙ строки:
 *   read:src/Main.java
 *   Объясни этот код
 */
public class ReadCommand implements ContextExpander {

    private static final long MAX_FILE_BYTES = 512L * 1024; // 512 KB

    @Override
    public boolean matches(String input) {
        return input.toLowerCase(Locale.ROOT).startsWith("read:");
    }

    @Override
    public String expand(String input) throws IOException {
        String raw = input.substring(5).trim();

        // Путь — только до первой строки; всё после '\n' — запрос пользователя.
        int nl = raw.indexOf('\n');
        if (nl >= 0) raw = raw.substring(0, nl).trim();

        if (raw.length() >= 2 && raw.startsWith("\"") && raw.endsWith("\"")) {
            raw = raw.substring(1, raw.length() - 1);
        }
        if (raw.isEmpty()) {
            throw new IOException("usage: `read:<path>` "
                    + "(or `read:@<path>` to resolve against the last read file's directory)");
        }

        Path p = resolvePath(raw);
        if (!Files.exists(p)) {
            throw new IOException("file not found: " + p);
        }
        if (!Files.isRegularFile(p)) {
            throw new IOException("not a regular file: " + p);
        }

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
        RuntimeState.setLastReadDirectory(dir);

        StringBuilder sb = new StringBuilder();
        sb.append("=== FILE START: ").append(p).append(" ===\n");
        sb.append("dir: ").append(dir).append("\n");
        sb.append("file: ").append(p.getFileName()).append("\n");
        sb.append("size: ").append(size).append(" bytes\n");
        sb.append("lines: ").append(lines).append("\n");
        sb.append("mtime: ").append(mtime == null ? "?" : mtime).append("\n");
        sb.append("encoding: UTF-8\n");
        sb.append("note: relative references inside this file resolve against \"dir\". ")
                .append("To load them, use `read:@<relative-path>` ")
                .append("(e.g. `read:@../shared/util.h`).\n");
        sb.append("--- content ---\n");
        sb.append(content);
        if (!content.endsWith("\n")) sb.append("\n");
        sb.append("=== FILE END: ").append(p).append(" ===\n");
        return sb.toString();
    }

    @Override
    public String getName() {
        return "read:<path> | read:@<relative-path>";
    }

    @Override
    public String getDescription() {
        return "Read a text file (max 512 KB) and inject it into the chat context. "
                + "Path resolves against the working directory (see `cd:`). "
                + "`read:@<path>` resolves against the directory of the last read file "
                + "— useful for following relative references found inside another file. "
                + "Follow-up question may go on the second line.";
    }

    /**
     * Общий резолвер пути. Используется и {@link ReadDirCommand}.
     *
     *   @<rel>  → относительно RuntimeState.getLastReadDirectory()
     *             (fallback: рабочий каталог)
     *   ~...    → домашний каталог пользователя
     *   /...    → абсолютный
     *   иначе   → относительно RuntimeState.getWorkingDirectory()
     */
    static Path resolvePath(String raw) {
        if (raw == null || raw.isEmpty()) {
            throw new IllegalArgumentException("empty path");
        }

        // @<rel> — относительно последнего прочитанного файла
        if (raw.startsWith("@")) {
            String rel = raw.substring(1).trim();
            String base = RuntimeState.getLastReadDirectory();
            if (base == null || base.isBlank()) {
                base = RuntimeState.getWorkingDirectory();
            }
            return Paths.get(base).resolve(rel).normalize();
        }

        // ~ expansion
        if (raw.equals("~") || raw.startsWith("~/") || raw.startsWith("~\\")) {
            String home = System.getProperty("user.home", "");
            raw = raw.length() <= 1 ? home : home + raw.substring(1);
        }

        Path p = Paths.get(raw);
        if (!p.isAbsolute()) {
            p = Paths.get(RuntimeState.getWorkingDirectory()).resolve(raw);
        }
        return p.normalize();
    }
}