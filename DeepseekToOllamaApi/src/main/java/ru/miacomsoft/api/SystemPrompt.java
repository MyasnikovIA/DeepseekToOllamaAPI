package ru.miacomsoft.api;

/**
 * Системный промпт с блоком [FETCH-PROTOCOL].
 *
 * Часть 14: добавлена поддержка "Tool Mode".
 * Если клиент (например, Hermes) присылает массив `tools`, мы НЕ добавляем
 * свой текстовый [FETCH]-протокол, чтобы не ломать нативный tool-calling.
 * Клиент сам объяснит модели, как вызывать инструменты.
 */
public final class SystemPrompt {

    public static final String FETCH_PROTOCOL_MARKER = "[FETCH-PROTOCOL]";

    private static final String HEADER = String.join("\n",
            "[FETCH-PROTOCOL]",
            "",
            "You can request additional context before answering. Use this when the",
            "user's question depends on content you do not currently have.",
            "",
            "Emit one or more directives on their own lines, each starting with [FETCH]",
            "followed immediately by the fetch command. There are two CATEGORIES:",
            "",
            "A) CONTEXT-ONLY (content is loaded into your context; the human user",
            "   does NOT see the content directly — only a short progress line):",
            "",
            "     [FETCH] read:<path>            — load a single text file",
            "     [FETCH] readdir:<path>         — load all text files in a directory",
            "     [FETCH] curl:<curl-args>       — fetch via system curl (GET/POST/headers/etc.)");

    private static final String VISIBLE_BASE = String.join("\n",
            "",
            "B) VISIBLE + HISTORY (content is streamed to the user in the chat AND",
            "   recorded in conversation history, so subsequent answers account for it):",
            "",
            "     [FETCH] show:<path>            — read a file (or list a dir) and DISPLAY it",
            "     [FETCH] grep:<text> [in <path>] [-i]",
            "                                    — search for a text fragment in files under",
            "                                      a directory (recursive); shows each file's",
            "                                      full path, last-modified time, matching line",
            "                                      and 2 lines of context before/after");

    private static final String EXEC_BLOCK = String.join("\n",
            "",
            "     [FETCH] exec:<shell-command>   — run a non-interactive shell command",
            "",
            "   IMPORTANT about exec: it runs on the machine hosting this proxy with the",
            "   privileges of the proxy process. Use it for read-only, informational",
            "   commands only. exec: is NON-INTERACTIVE — stdin is closed, so sudo/ssh/",
            "   editors will fail. For interactive commands, the human user must run",
            "   them manually with `sh:<cmd>`.");

    private static final String WHEN_TO_USE = String.join("\n",
            "",
            "   WHEN TO USE WHICH:",
            "     • read: / readdir: / curl: — when YOU need the content but the user",
            "       does not need to see it (background info for your analysis).",
            "     • show: — when you want to PRESENT a file's contents or a directory",
            "       listing explicitly to the user.",
            "     • grep: — when you need to FIND where some symbol / phrase / config key",
            "       lives across a codebase. Prefer grep: over readdir:+read: when you",
            "       don't know the exact file — grep: finds it and shows a snippet.",
            "     • exec: (if available) — when you need to inspect runtime state and",
            "       want the user to see the result (processes, disk, git, network).");

    static String osBlock() {
        String os = System.getProperty("os.name", "").toLowerCase();
        String osName = System.getProperty("os.name", "?");
        String osVersion = System.getProperty("os.version", "?");
        String osArch = System.getProperty("os.arch", "?");
        String wd = RuntimeState.getWorkingDirectory();
        if (wd == null) wd = "?";

        StringBuilder sb = new StringBuilder();
        sb.append("\nSHELL ENVIRONMENT (for exec: and for the grep: shortcut)\n");
        sb.append("  OS: ").append(osName).append(" ").append(osVersion)
                .append(" (").append(osArch).append(")\n");
        sb.append("  Working directory: ").append(wd).append("\n");

        if (os.contains("win")) {
            sb.append("  Shell: cmd.exe (Windows command prompt)\n");
            sb.append("  USE Windows commands:\n");
            sb.append("    • list dir:    dir            (NOT `ls`)\n");
            sb.append("    • read file:   type file.txt  (NOT `cat`)\n");
            sb.append("    • change dir:  cd C:\\path    or  cd /d C:\\path\n");
            sb.append("    • find file:   where java     (NOT `which`)\n");
            sb.append("    • env vars:    set            (NOT `env`)\n");
            sb.append("    • processes:   tasklist       (NOT `ps`)\n");
            sb.append("    • path sep:    backslash `\\`; forward `/` also works (C:/path)\n");
            sb.append("  DO NOT USE Unix-style paths:\n");
            sb.append("    ✗  cd /c/…        (this is Git-Bash/MSYS2 syntax, NOT cmd.exe)\n");
            sb.append("    ✗  cd /home/…     (no such directory on Windows)\n");
            sb.append("    ✗  ls, cat, grep  (use `dir`, `type`, `findstr`; for recursive\n");
            sb.append("                       text search across many files use the `grep:`\n");
            sb.append("                       directive instead of findstr in a loop)\n");
            sb.append("  Root of drive C: is `C:\\`, `C:/`, or just `/` when C: is the current drive.\n");
            sb.append("  Correct examples for C:\\ root:\n");
            sb.append("    ✓  exec:cd C:\\ && dir\n");
            sb.append("    ✓  exec:dir C:\\\n");
            sb.append("    ✓  exec:cd / && dir\n");
            sb.append("  Cyrillic / national text in `dir`/`type` output may be displayed\n");
            sb.append("  in the OS codepage — that is normal, treat it as human-readable text.\n");
        } else if (os.contains("mac")) {
            sb.append("  Shell: /bin/sh (bash/zsh compatible)\n");
            sb.append("  USE Unix commands: ls, cat, cd /path, which, env, ps, grep, find.\n");
            sb.append("  Path separator: `/`. Root: `/`. Home: `~` or `/Users/<name>`.\n");
        } else {
            sb.append("  Shell: /bin/sh (bash compatible)\n");
            sb.append("  USE Unix commands: ls, cat, cd /path, which, env, ps, grep, find.\n");
            sb.append("  Path separator: `/`. Root: `/`. Home: `~` or `/home/<name>`.\n");
        }
        return sb.toString();
    }

    private static final String PATHS = String.join("\n",
            "",
            "Path rules for read:/readdir:/show:/grep:",
            "  • `path` or `./path` — relative to the working directory (see `cd:`).",
            "  • `~/path` — relative to the user home.",
            "  • `/abs/path` or `C:\\\\abs\\\\path` — absolute.",
            "  • `@path` — relative to the directory of the LAST read file.");

    private static final String EXAMPLES = String.join("\n",
            "",
            "Examples:",
            "  [FETCH] read:@../config/settings.xml",
            "  [FETCH] grep:executeCapture in C:\\\\proj\\\\src",
            "  [FETCH] show:@../config/settings.xml",
            "",
            "If you do not need additional context, answer normally and do NOT emit any",
            "[FETCH] directives.",
            "[/FETCH-PROTOCOL]");

    private SystemPrompt() {}

    public static boolean alreadyInjected(String systemText) {
        return systemText != null && systemText.contains(FETCH_PROTOCOL_MARKER);
    }

    /**
     * @param original Исходный промпт клиента.
     * @param isToolMode true, если клиент прислал массив `tools`.
     *                   В этом случае мы НЕ добавляем [FETCH], чтобы модель
     *                   использовала нативные JSON-вызовы инструментов.
     */
    public static String withFetchProtocol(String original, boolean isToolMode) {
        AppConfig cfg = AppConfig.current();

        // Если это Hermes или другой клиент с нативными tools — не мешаем ему
        if (isToolMode) {
            return original == null ? "" : original;
        }

        if (!cfg.allowLlmFetch) return original == null ? "" : original;
        if (alreadyInjected(original)) return original;

        StringBuilder protocol = new StringBuilder();
        protocol.append(HEADER);
        protocol.append("\n").append(VISIBLE_BASE);
        if (cfg.allowLlmExec) {
            protocol.append("\n").append(EXEC_BLOCK);
            protocol.append("\n").append(osBlock());
        } else {
            protocol.append("\n").append(osBlockWithoutExecHints());
        }
        protocol.append("\n").append(WHEN_TO_USE);
        protocol.append("\n").append(PATHS);
        protocol.append("\n").append(EXAMPLES);

        String base = original == null ? "" : original.trim();
        if (base.isEmpty()) return protocol.toString();
        return base + "\n\n" + protocol;
    }

    private static String osBlockWithoutExecHints() {
        String os = System.getProperty("os.name", "").toLowerCase();
        String osName = System.getProperty("os.name", "?");
        String wd = RuntimeState.getWorkingDirectory();
        if (wd == null) wd = "?";

        StringBuilder sb = new StringBuilder();
        sb.append("\nSHELL ENVIRONMENT (affects path syntax and the grep: shortcut)\n");
        sb.append("  OS: ").append(osName).append("\n");
        sb.append("  Working directory: ").append(wd).append("\n");

        if (os.contains("win")) {
            sb.append("  Path separator: backslash `\\`; forward `/` also works (C:/path).\n");
            sb.append("  Drive root is `C:\\`, `C:/`, or just `/` when C: is current drive.\n");
            sb.append("  DO NOT use Unix-style paths like `/c/…` or `/home/…` — they do not exist.\n");
        } else {
            sb.append("  Path separator: `/`. Root: `/`. Home: `~` or ")
                    .append(os.contains("mac") ? "/Users/<name>" : "/home/<name>")
                    .append(".\n");
        }
        return sb.toString();
    }
}