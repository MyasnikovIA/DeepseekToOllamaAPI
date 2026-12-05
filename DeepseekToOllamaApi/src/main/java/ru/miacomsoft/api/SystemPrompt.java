package ru.miacomsoft.api;

/**
 * Системный промпт с блоком [FETCH-PROTOCOL].
 *
 * Часть 10.1: добавлен OS-блок — явное описание, на какой ОС работает прокси
 * и какие команды использовать в exec:. LLM часто путала Unix-пути (/c/, /home/)
 * с Windows-путями (C:\...) и получала exit=1. Теперь промпт явно говорит,
 * что `cd /c/…` на Windows не работает.
 */
public final class SystemPrompt {

    public static final String FETCH_PROTOCOL_MARKER = "[FETCH-PROTOCOL]";

    // ============================================================
    //  Заголовок и категории директив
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
            "     [FETCH] curl:<curl-args>       — fetch via system curl (GET/POST/headers/etc.)",
            "",
            "B) VISIBLE + HISTORY (content is streamed to the user in the chat AND",
            "   recorded in conversation history, so subsequent answers account for it):");

    private static final String EXEC_SECTION = String.join("\n",
            "",
            "     [FETCH] exec:<shell-command>   — run a non-interactive shell command",
            "     [FETCH] show:<path>            — read a file (or list a dir) and DISPLAY it",
            "",
            "   WHEN TO USE WHICH:",
            "     • read: / readdir: / curl: — when YOU need the content but the user",
            "       does not need to see it (background info for your analysis).",
            "     • exec: — when you need to inspect the runtime state (processes, disk,",
            "       git, network, file listing) and want the user to see the result.",
            "     • show: — when you want to PRESENT a file's contents or a directory",
            "       listing explicitly to the user (e.g. \"here is what's in the file\").",
            "",
            "   IMPORTANT about exec: it runs on the machine hosting this proxy with the",
            "   privileges of the proxy process. Use it for read-only, informational",
            "   commands only. exec: is NON-INTERACTIVE — stdin is closed, so sudo/ssh/",
            "   editors will fail. For interactive commands, the human user must run",
            "   them manually with `sh:<cmd>`.");

    // ============================================================
    //  OS-блок — генерируется динамически
    // ============================================================

    /**
     * Возвращает текстовое описание ОС и правил работы с ней.
     * Это критично для LLM: без явного «ты на Windows» модель галлюцинирует
     * Unix-синтаксис (`cd /c/`, `/home/`, `ls` вместо `dir`).
     */
    static String osBlock() {
        String os = System.getProperty("os.name", "").toLowerCase();
        String osName = System.getProperty("os.name", "?");
        String osVersion = System.getProperty("os.version", "?");
        String osArch = System.getProperty("os.arch", "?");
        String wd = RuntimeState.getWorkingDirectory();
        if (wd == null) wd = "?";

        StringBuilder sb = new StringBuilder();
        sb.append("\nSHELL ENVIRONMENT (for exec:)\n");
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
            sb.append("    ✗  ls, cat, grep  (use `dir`, `type`, `findstr`)\n");
            sb.append("  Root of drive C: is `C:\\`, `C:/`, or just `/` when C: is the current drive.\n");
            sb.append("  Correct examples for C:\\ root:\n");
            sb.append("    ✓  exec:cd C:\\ && dir\n");
            sb.append("    ✓  exec:dir C:\\\n");
            sb.append("    ✓  exec:cd / && dir\n");
            sb.append("    ✓  exec:dir C:\\Users\n");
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
            "Path rules for read:/readdir:/show:",
            "  • `path` or `./path` — relative to the working directory.",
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
            "  # You need to know what is actually listening on the server, and want the",
            "  # user to see the result as well:",
            "  [FETCH] exec:ss -tlnp              (Linux)",
            "  [FETCH] exec:netstat -ano          (Windows)",
            "",
            "  # The user asked \"show me that config file\" — display it explicitly:",
            "  [FETCH] show:@../config/settings.xml",
            "",
            "After your [FETCH] lines, the system will:",
            "  1. pause your current answer,",
            "  2. run each directive sequentially (for exec:/show: the output streams",
            "     to the user in real time),",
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
        if (cfg.allowLlmExec) {
            protocol.append("\n").append(EXEC_SECTION);
            protocol.append("\n").append(osBlock());
        }
        protocol.append("\n").append(PATHS);
        protocol.append("\n").append(EXAMPLES);

        String base = original == null ? "" : original.trim();
        if (base.isEmpty()) return protocol.toString();
        return base + "\n\n" + protocol;
    }
}