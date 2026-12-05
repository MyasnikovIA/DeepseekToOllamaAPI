package ru.miacomsoft.api.commands;

import ru.miacomsoft.api.AppConfig;
import ru.miacomsoft.api.CommandExecutor;
import ru.miacomsoft.api.RuntimeState;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Команда "grep:<text> [in <path>] [-i]" — поиск подстроки в текстовых
 * файлах каталога (рекурсивно) или в одном файле.
 *
 * Видимый экспандер — как exec: и show:
 *   - каждый найденный фрагмент стримится в чат пользователю;
 *   - структурированный блок === GREP START/END === уходит в историю LLM;
 *   - при вызове из [FETCH] ведёт себя так же.
 *
 * Формы:
 *   grep:foo                              — поиск в рабочем каталоге (cd:)
 *   grep:foo in C:\proj\src               — поиск в указанном каталоге
 *   grep:foo in C:\proj\src\Main.java     — поиск в одном файле
 *   grep:"logged in users"                — текст с пробелами (в кавычках)
 *   grep:foo in C:\proj -i                — без учёта регистра
 *   grep:"error code" in "C:\My Docs"     — путь с пробелами (в кавычках)
 *
 * Правила:
 *   - ` in ` — разделитель текста и пути; если текст содержит ` in `,
 *     оберните текст в кавычки;
 *   - фильтр файлов — по AppConfig.inlineExtensions (как readdir:);
 *   - рекурсивный обход, с пропуском типовых «мусорных» каталогов;
 *   - лимиты: 512 KB/файл, 1000 файлов, 100 совпадений, глубина 50;
 *   - контекст: 2 строки до + 2 после совпадения;
 *   - длинные строки (> 300 символов) обрезаются с «…».
 *
 * Формат блока (для LLM):
 *
 *   === GREP START ===
 *   pattern: "foo"
 *   path: /abs/dir
 *   flags: -i
 *   scanned: 47 files, matched: 12 matches in 3 files
 *   --- /abs/dir/src/Main.java ---
 *   modified: 2024-11-01T10:23:45Z
 *   [line 42]
 *      40    line 40
 *      41    line 41
 *      42 >>> matching line
 *      43    line 43
 *      44    line 44
 *   [line 87]
 *      ...
 *   === GREP END ===
 */
public class GrepCommand implements ContextExpander {

    private static final long MAX_FILE_BYTES = 512L * 1024;
    private static final int  MAX_FILES_SCANNED = 1000;
    private static final int  MAX_MATCHES = 100;
    private static final int  CONTEXT_LINES = 2;
    private static final int  MAX_LINE_DISPLAY_CHARS = 300;
    private static final int  MAX_DEPTH = 50;

    /** Каталоги, которые не обходим (регистронезависимо). */
    private static final Set<String> SKIP_DIRS = Set.of(
            ".git", ".svn", ".hg", "node_modules", "target", "build", "dist",
            "bin", "obj", ".idea", ".gradle", "__pycache__", ".venv", "venv",
            ".next", ".nuxt", "out", "coverage", ".mvn", ".pytest_cache"
    );

    @Override
    public boolean matches(String input) {
        String lower = input.toLowerCase(Locale.ROOT);
        return lower.equals("grep")
                || lower.equals("grep:")
                || lower.startsWith("grep:");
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

    // ============================================================
    //  Парсинг аргументов
    // ============================================================

    private static final class GrepArgs {
        String text;
        String path;              // null → cwd
        boolean caseInsensitive;
    }

    private GrepArgs parseArgs(String input) throws IOException {
        int colonIdx = input.indexOf(':');
        String raw = colonIdx >= 0 ? input.substring(colonIdx + 1) : "";
        int nl = raw.indexOf('\n');
        if (nl >= 0) raw = raw.substring(0, nl);
        raw = raw.trim();

        if (raw.isEmpty()) {
            throw new IOException("usage: `grep:<text> [in <path>] [-i]`. "
                    + "Examples: `grep:error`, `grep:error in C:\\logs`, "
                    + "`grep:\"logged in\" in src -i`.");
        }

        GrepArgs a = new GrepArgs();
        String rest;

        // 1. Текст: в кавычках или до " in " / " -"
        if (raw.startsWith("\"")) {
            int end = findClosingQuote(raw, 1);
            if (end < 0) throw new IOException("unterminated quote in pattern");
            a.text = raw.substring(1, end);
            rest = raw.substring(end + 1).trim();
        } else {
            int inIdx = raw.indexOf(" in ");
            int flagIdx = raw.indexOf(" -");
            int cut = -1;
            if (inIdx >= 0 && flagIdx >= 0) cut = Math.min(inIdx, flagIdx);
            else if (inIdx >= 0) cut = inIdx;
            else if (flagIdx >= 0) cut = flagIdx;

            if (cut >= 0) {
                a.text = raw.substring(0, cut).trim();
                rest = raw.substring(cut).trim();
            } else {
                a.text = raw;
                rest = "";
            }
        }

        if (a.text.isEmpty()) {
            throw new IOException("empty search pattern");
        }

        // 2. Путь и флаги
        while (!rest.isEmpty()) {
            if (rest.startsWith("in ")) {
                rest = rest.substring(3).trim();
                if (rest.startsWith("\"")) {
                    int end = findClosingQuote(rest, 1);
                    if (end < 0) throw new IOException("unterminated quote in path");
                    a.path = rest.substring(1, end);
                    rest = rest.substring(end + 1).trim();
                } else {
                    int nextFlag = rest.indexOf(" -");
                    if (nextFlag >= 0) {
                        a.path = rest.substring(0, nextFlag).trim();
                        rest = rest.substring(nextFlag).trim();
                    } else {
                        a.path = rest.trim();
                        rest = "";
                    }
                }
            } else if (rest.startsWith("-i")) {
                a.caseInsensitive = true;
                rest = rest.substring(2).trim();
            } else if (rest.startsWith("-F")) {
                rest = rest.substring(2).trim(); // default; ignored
            } else if (rest.startsWith("-r") || rest.startsWith("-R")) {
                rest = rest.substring(2).trim(); // always recursive; ignored
            } else {
                throw new IOException("unknown option: `" + rest + "`. "
                        + "Supported: -i (case-insensitive), -F (fixed, default), -r (recursive, default).");
            }
        }

        return a;
    }

    private static int findClosingQuote(String s, int from) {
        for (int i = from; i < s.length(); i++) {
            if (s.charAt(i) == '"') return i;
        }
        return -1;
    }

    // ============================================================
    //  Основной поток
    // ============================================================

    private String runAndBuild(String input, CommandExecutor.OutputCallback sink) throws IOException {
        GrepArgs a = parseArgs(input);

        Path root = a.path == null
                ? Paths.get(RuntimeState.getWorkingDirectory())
                : ReadCommand.resolvePath(a.path);

        if (!Files.exists(root)) {
            throw new IOException("path not found: " + root);
        }

        if (Files.isRegularFile(root)) {
            return searchSingleFile(root, a, sink);
        }
        if (!Files.isDirectory(root)) {
            throw new IOException("not a file or directory: " + root);
        }
        return searchDirectory(root, a, sink);
    }

    // ============================================================
    //  Один файл
    // ============================================================

    private String searchSingleFile(Path file, GrepArgs a, CommandExecutor.OutputCallback sink) throws IOException {
        long size = Files.size(file);
        if (size > MAX_FILE_BYTES) {
            throw new IOException("file too large: " + size + " bytes (max " + MAX_FILE_BYTES + ")");
        }

        Instant mtime = safeMtime(file);
        List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        List<List<String>> contexts = collectContexts(lines, a);

        if (sink != null) {
            sink.onOutput("🔍 grep: \"" + a.text + "\" in `" + file + "`"
                    + (a.caseInsensitive ? " (-i)" : "") + "\n");
            if (contexts.isEmpty()) {
                sink.onOutput("_(no matches)_\n");
            } else {
                emitFileHeaderToSink(sink, file, mtime);
                for (List<String> ctx : contexts) {
                    sink.onOutput("```text\n");
                    for (String cl : ctx) sink.onOutput(cl + "\n");
                    sink.onOutput("```\n");
                }
            }
        }

        StringBuilder sb = new StringBuilder();
        sb.append("=== GREP START ===\n");
        sb.append("pattern: \"").append(a.text).append("\"\n");
        sb.append("path: ").append(file).append("\n");
        if (a.caseInsensitive) sb.append("flags: -i\n");
        sb.append("matches: ").append(contexts.size()).append("\n");
        if (!contexts.isEmpty()) {
            sb.append("--- ").append(file).append(" ---\n");
            sb.append("modified: ").append(mtime == null ? "?" : mtime).append("\n");
            for (List<String> ctx : contexts) {
                appendContextToBlock(sb, ctx);
            }
        } else {
            sb.append("(no matches)\n");
        }
        sb.append("=== GREP END ===\n");
        return sb.toString();
    }

    // ============================================================
    //  Каталог
    // ============================================================

    private String searchDirectory(Path root, GrepArgs a, CommandExecutor.OutputCallback sink) throws IOException {
        Set<String> inlineExt = AppConfig.current().inlineExtensions;
        boolean allowAll = inlineExt != null && inlineExt.contains("*");

        // Порядок файлов стабилен — LinkedHashMap.
        Map<Path, FileGroup> groups = new LinkedHashMap<>();
        final int[] scanned = {0};
        final int[] matches = {0};

        Files.walkFileTree(root, java.util.EnumSet.noneOf(java.nio.file.FileVisitOption.class), MAX_DEPTH,
                new SimpleFileVisitor<Path>() {
                    @Override
                    public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                        if (dir.equals(root)) return FileVisitResult.CONTINUE;
                        String name = dir.getFileName() == null ? "" : dir.getFileName().toString().toLowerCase(Locale.ROOT);
                        if (SKIP_DIRS.contains(name)) return FileVisitResult.SKIP_SUBTREE;
                        if (matches[0] >= MAX_MATCHES) return FileVisitResult.TERMINATE;
                        return FileVisitResult.CONTINUE;
                    }

                    @Override
                    public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                        if (matches[0] >= MAX_MATCHES) return FileVisitResult.TERMINATE;
                        if (scanned[0] >= MAX_FILES_SCANNED) return FileVisitResult.TERMINATE;

                        if (!attrs.isRegularFile()) return FileVisitResult.CONTINUE;
                        if (!allowAll && !isInlineExt(file.getFileName().toString(), inlineExt)) {
                            return FileVisitResult.CONTINUE;
                        }
                        if (attrs.size() > MAX_FILE_BYTES) return FileVisitResult.CONTINUE;

                        scanned[0]++;
                        try {
                            List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                            List<List<String>> contexts = collectContexts(lines, a);
                            if (!contexts.isEmpty()) {
                                // обрезаем, если уже набралось больше MAX_MATCHES
                                int room = MAX_MATCHES - matches[0];
                                if (contexts.size() > room) contexts = contexts.subList(0, room);
                                matches[0] += contexts.size();
                                FileGroup g = new FileGroup(file, safeMtime(file));
                                g.contexts.addAll(contexts);
                                groups.put(file, g);
                            }
                        } catch (IOException ignored) {
                            // нечитаемый файл — пропускаем
                        }
                        return FileVisitResult.CONTINUE;
                    }
                });

        // --- sink ---
        if (sink != null) {
            sink.onOutput("🔍 grep: \"" + a.text + "\" in `" + root + "`"
                    + (a.caseInsensitive ? " (-i)" : "") + "\n");
            if (groups.isEmpty()) {
                sink.onOutput("_(no matches in " + scanned[0] + " file(s))_\n");
            } else {
                for (FileGroup g : groups.values()) {
                    emitFileHeaderToSink(sink, g.file, g.mtime);
                    for (List<String> ctx : g.contexts) {
                        sink.onOutput("```text\n");
                        for (String cl : ctx) sink.onOutput(cl + "\n");
                        sink.onOutput("```\n");
                    }
                }
            }
        }

        // --- LLM block ---
        StringBuilder sb = new StringBuilder();
        sb.append("=== GREP START ===\n");
        sb.append("pattern: \"").append(a.text).append("\"\n");
        sb.append("path: ").append(root).append("\n");
        if (a.caseInsensitive) sb.append("flags: -i\n");
        sb.append("scanned: ").append(scanned[0]).append(" files, matched: ")
                .append(matches[0]).append(" matches in ")
                .append(groups.size()).append(" file(s)\n");
        if (groups.isEmpty()) {
            sb.append("(no matches)\n");
        } else {
            for (FileGroup g : groups.values()) {
                sb.append("--- ").append(g.file).append(" ---\n");
                sb.append("modified: ").append(g.mtime == null ? "?" : g.mtime).append("\n");
                for (List<String> ctx : g.contexts) {
                    appendContextToBlock(sb, ctx);
                }
            }
        }
        sb.append("=== GREP END ===\n");
        return sb.toString();
    }

    // ============================================================
    //  Сбор контекста
    // ============================================================

    private static List<List<String>> collectContexts(List<String> lines, GrepArgs a) {
        String needle = a.caseInsensitive ? a.text.toLowerCase(Locale.ROOT) : a.text;
        List<List<String>> contexts = new ArrayList<>();

        for (int i = 0; i < lines.size() && contexts.size() < MAX_MATCHES; i++) {
            String line = lines.get(i);
            String haystack = a.caseInsensitive ? line.toLowerCase(Locale.ROOT) : line;
            if (!haystack.contains(needle)) continue;

            int from = Math.max(0, i - CONTEXT_LINES);
            int to = Math.min(lines.size() - 1, i + CONTEXT_LINES);
            List<String> ctx = new ArrayList<>();
            ctx.add("[line " + (i + 1) + "]");
            for (int j = from; j <= to; j++) {
                String source = lines.get(j);
                if (source.length() > MAX_LINE_DISPLAY_CHARS) {
                    source = source.substring(0, MAX_LINE_DISPLAY_CHARS) + "…";
                }
                String marker = (j == i) ? ">>>" : "   ";
                ctx.add(String.format("%5d %s %s", j + 1, marker, source));
            }
            contexts.add(ctx);
        }
        return contexts;
    }

    private static void appendContextToBlock(StringBuilder sb, List<String> ctx) {
        for (String line : ctx) sb.append(line).append("\n");
        sb.append("\n");
    }

    private void emitFileHeaderToSink(CommandExecutor.OutputCallback sink, Path file, Instant mtime) {
        sink.onOutput("\n📄 `" + file + "`"
                + (mtime == null ? "" : "  _(modified: " + mtime + ")_")
                + "\n");
    }

    // ============================================================
    //  Helpers
    // ============================================================

    private static final class FileGroup {
        final Path file;
        final Instant mtime;
        final List<List<String>> contexts = new ArrayList<>();

        FileGroup(Path file, Instant mtime) {
            this.file = file;
            this.mtime = mtime;
        }
    }

    private static Instant safeMtime(Path file) {
        try { return Files.getLastModifiedTime(file).toInstant(); }
        catch (IOException e) { return null; }
    }

    private static boolean isInlineExt(String name, Set<String> exts) {
        if (name == null || exts == null || exts.isEmpty()) return false;
        int dot = name.lastIndexOf('.');
        if (dot < 0 || dot == name.length() - 1) return false;
        return exts.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }

    @Override
    public String getName() {
        return "grep:<text> [in <path>] [-i]";
    }

    @Override
    public String getDescription() {
        return "Search for a text fragment inside files under a directory (recursive) or in a "
                + "single file. For each match it shows the file's full path, last-modified time, "
                + "the matching line and 2 lines of context before/after. Output streams to the "
                + "chat AND is recorded into the LLM history. "
                + "` in <path>` sets the base path (default: working directory); "
                + "`-i` makes the search case-insensitive. "
                + "Quote the pattern if it contains ` in ` or spaces.";
    }
}