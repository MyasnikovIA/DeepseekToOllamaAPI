package ru.miacomsoft.api;

/**
 * Системный промпт с блоком [FETCH-PROTOCOL].
 *
 * Часть 11: исправлена категоризация.
 *   - show: и grep: — безопасные файловые читатели, гейтятся только
 *     allow_llm_fetch (как read:/readdir:/curl:). Раньше ошибочно
 *     попадали в EXEC_SECTION и пропадали при allow_llm_exec=false.
 *   - exec: и OS-блок — гейтятся allow_llm_exec (shell-выполнение).
 *   - добавлено явное указание на паттерн `cd:<dir>` + `grep:<text>`
 *     (поиск в текущем рабочем каталоге, рекурсивно).
 */
public final class SystemPrompt {

    public static final String FETCH_PROTOCOL_MARKER = "[FETCH-PROTOCOL]";

    private static final String TOOL_CALLS_NOTE = String.join("\n",
            "",
            "   NOTE ABOUT TOOLS: this proxy also understands standard OpenAI tool calls",
            "   (`list_directory`, `read_file`, `search_files`, `execute_command`) and will",
            "   execute them automatically, even if you output them as plain JSON text.",
            "   However, the `[FETCH]` directives above are MORE flexible (they support",
            "   `grep:` with 2-line context, `curl:` with arbitrary flags, `show:` for",
            "   displaying files, etc.). Prefer `[FETCH]` when in doubt.");

    // ============================================================
    //  Заголовок и категория A (контекст-only)
    // ============================================================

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

    // ============================================================
    //  Категория B: видимые экспандеры.
    //  Часть 11: show: и grep: — ВСЕГДА (gated only by allow_llm_fetch).
    //  exec: — опционально (gated by allow_llm_exec).
    // ============================================================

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
            "                                      and 2 lines of context before/after",
            "",
            "   SHORTCUT for grep: if you already know the directory, you can omit",
            "   `in <path>`: grep: uses the current working directory (see SHELL",
            "   ENVIRONMENT below). For example, after `cd:<dir>` is applied by the",
            "   user or by an earlier step, `[FETCH] grep:foo` searches recursively",
            "   inside that directory. When in doubt, pass the path explicitly:",
            "   `[FETCH] grep:foo in C:\\\\proj\\\\src`.");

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

    // ============================================================
    //  OS-блок — генерируется динамически
    // ============================================================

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

    // ============================================================
    //  Пути и примеры
    // ============================================================

    private static final String PATHS = String.join("\n",
            "",
            "Path rules for read:/readdir:/show:/grep:",
            "  • `path` or `./path` — relative to the working directory (see `cd:`).",
            "  • `~/path` — relative to the user home.",
            "  • `/abs/path` or `C:\\\\abs\\\\path` — absolute.",
            "  • `@path` — relative to the directory of the LAST read file.",
            "    Prefer `@…` when the reference comes from inside another loaded file,",
            "    because that file's block includes a `dir:` line telling you its base.");

    private static final String EXAMPLES = String.join("\n",
            "",
            "Examples:",
            "",
            "  # A loaded file at /proj/src/Main.java contains `// see ../config/settings.xml`.",
            "  # You need the settings to understand the code — load them silently:",
            "  [FETCH] read:@../config/settings.xml",
            "",
            "  # You don't know which file defines `executeCapture`. Search the project:",
            "  [FETCH] grep:executeCapture in C:\\\\proj\\\\src",
            "",
            "  # Same, but the user (or a previous step) already set cwd to C:\\proj:",
            "  [FETCH] grep:executeCapture",
            "",
            "  # The user asked \"show me that config file\" — display it explicitly:",
            "  [FETCH] show:@../config/settings.xml",
            "",
            "  # Runtime state (if exec: is available):",
            "  [FETCH] exec:netstat -ano          (Windows)",
            "  [FETCH] exec:ss -tlnp              (Linux)",
            "",
            "After your [FETCH] lines, the system will:",
            "  1. pause your current answer,",
            "  2. run each directive sequentially (for exec:/show:/grep: the output",
            "     streams to the user in real time),",
            "  3. append the results to the conversation as a user message tagged",
            "     `[system: automatic refinement, iteration N]`,",
            "  4. call you again to continue.",
            "",
            "Do not invent file contents or command output — if a fetch fails, say so",
            "and continue with the information you do have. Do not issue [FETCH] for",
            "paths already visible in the conversation.",
            "",
            "If you do not need additional context, answer normally and do NOT emit any",
            "[FETCH] directives.",
            "[/FETCH-PROTOCOL]");

    private SystemPrompt() {}

    public static boolean alreadyInjected(String systemText) {
        return systemText != null && systemText.contains(FETCH_PROTOCOL_MARKER);
    }

    public static String withFetchProtocol(String original) {
        AppConfig cfg = AppConfig.current();
        if (!cfg.allowLlmFetch) return original == null ? "" : original;
        if (alreadyInjected(original)) return original;

        StringBuilder protocol = new StringBuilder();
        protocol.append(HEADER);
        protocol.append("\n").append(VISIBLE_BASE);
        if (cfg.allowLlmExec) {
            protocol.append("\n").append(EXEC_BLOCK);
            protocol.append("\n").append(osBlock());
        } else {
            // Без exec: — OS-блок всё равно полезен (для grep-шортката и путей),
            // но без описания exec:-команд.
            protocol.append("\n").append(osBlockWithoutExecHints());
        }
        protocol.append("\n").append(WHEN_TO_USE);
        protocol.append("\n").append(PATHS);
        protocol.append("\n").append(EXAMPLES);

        String base = original == null ? "" : original.trim();
        if (base.isEmpty()) return protocol.toString();
        return base + "\n\n" + protocol;
    }

    /**
     * OS-блок без упоминаний exec:-команд (когда allow_llm_exec=false).
     * Нужен, чтобы LLM знала про backslash-пути и про то, что `cd /c/`
     * не работает, но не пыталась запускать shell-команды.
     */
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
            sb.append("  Cyrillic/national text in file contents is normal (UTF-8 or OS codepage).\n");
        } else {
            sb.append("  Path separator: `/`. Root: `/`. Home: `~` or ")
                    .append(os.contains("mac") ? "/Users/<name>" : "/home/<name>")
                    .append(".\n");
        }
        return sb.toString();
    }
}