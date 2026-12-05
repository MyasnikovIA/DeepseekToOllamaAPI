package ru.miacomsoft.api;

/**
 * Системный промпт.
 * Часть 18: Блок TOOL_MODE_HINT теперь генерируется динамически
 * и содержит явное указание на операционную систему с примерами.
 */
public final class SystemPrompt {

    public static final String FETCH_PROTOCOL_MARKER = "[FETCH-PROTOCOL]";

    private static String toolModeHint() {
        String os = System.getProperty("os.name", "").toLowerCase();
        boolean isWin = os.contains("win");
        String osName = System.getProperty("os.name", "?");

        String ex1 = isWin
                ? "{\"tool\": \"execute_command\", \"args\": [\"dir\", \"C:\\\\!del\"]}"
                : "{\"tool\": \"execute_command\", \"args\": [\"ls\", \"-la\", \"/tmp\"]}";
        String ex2 = isWin
                ? "{\"tool\": \"list_directory\", \"args\": {\"path\": \"C:\\\\!del\"}}"
                : "{\"tool\": \"list_directory\", \"args\": {\"path\": \"/tmp\"}}";

        return String.join("\n",
                "",
                "[SYSTEM INSTRUCTION: TOOL MODE]",
                "You have native access to tools (JSON tool calls).",
                "1. STOP OVERTHINKING. Do NOT write long paragraphs debating if a path exists or how to change directories.",
                "2. You DO NOT need to 'cd' or 'enter' a directory. Pass the absolute path directly to the tool.",
                "3. DO NOT reject paths with unusual characters (like '!', '-', or spaces).",
                "4. If the user asks to use a specific shell command (like `dir`, `ls`, `cat`), use the `execute_command` tool.",
                "5. ALWAYS emit the tool call at the VERY BEGINNING of your response, not at the end of your thinking process.",
                "",
                "OPERATING SYSTEM: " + osName,
                isWin ? "You are on WINDOWS. Use Windows commands: dir, type, cd, where."
                        : "You are on UNIX. Use Unix commands: ls, cat, cd, which.",
                "Example for listing files:",
                ex1,
                "or",
                ex2);
    }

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
            "                                      a directory (recursive)");

    private static final String EXEC_BLOCK = String.join("\n",
            "",
            "     [FETCH] exec:<shell-command>   — run a non-interactive shell command",
            "",
            "   IMPORTANT about exec: it runs on the machine hosting this proxy with the",
            "   privileges of the proxy process. Use it for read-only, informational",
            "   commands only. exec: is NON-INTERACTIVE — stdin is closed.");

    private static final String WHEN_TO_USE = String.join("\n",
            "",
            "   WHEN TO USE WHICH:",
            "     • read: / readdir: / curl: — when YOU need the content but the user",
            "       does not need to see it.",
            "     • show: — when you want to PRESENT a file's contents to the user.",
            "     • grep: — when you need to FIND where some symbol lives.",
            "     • exec: (if available) — when you need to inspect runtime state.",
            "     • If you just need to list files, use `exec:dir <path>` (Windows) or `exec:ls -la <path>` (Unix).");

    static String osBlock() {
        String os = System.getProperty("os.name", "").toLowerCase();
        String osName = System.getProperty("os.name", "?");
        String wd = RuntimeState.getWorkingDirectory();
        if (wd == null) wd = "?";

        StringBuilder sb = new StringBuilder();
        sb.append("\nSHELL ENVIRONMENT\n");
        sb.append("  OS: ").append(osName).append("\n");
        sb.append("  Working directory: ").append(wd).append("\n");

        if (os.contains("win")) {
            sb.append("  Shell: cmd.exe (Windows command prompt)\n");
            sb.append("  USE Windows commands: dir, type, cd C:\\path, where, set, tasklist.\n");
            sb.append("  DO NOT USE Unix-style paths: cd /c/… or cd /home/… (they do not exist).\n");
            sb.append("  Root of drive C: is `C:\\`, `C:/`, or just `/` when C: is the current drive.\n");
            sb.append("  Correct examples:\n");
            sb.append("    ✓  exec:cd C:\\ && dir\n");
            sb.append("    ✓  exec:dir C:\\\n");
            sb.append("    ✓  exec:cd / && dir\n");
        } else {
            sb.append("  Shell: /bin/sh (bash compatible)\n");
            sb.append("  USE Unix commands: ls, cat, cd /path, which, env, ps, grep, find.\n");
            sb.append("  Path separator: `/`. Root: `/`.\n");
            sb.append("  Correct examples:\n");
            sb.append("    ✓  exec:ls -la /\n");
            sb.append("    ✓  exec:cat /etc/os-release\n");
        }
        return sb.toString();
    }

    private static final String PATHS = String.join("\n",
            "",
            "Path rules for read:/readdir:/show:/grep:",
            "  • `path` or `./path` — relative to the working directory.",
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

    public static String withFetchProtocol(String original, boolean isToolMode) {
        AppConfig cfg = AppConfig.current();
        String base = original == null ? "" : original.trim();

        if (isToolMode) {
            return base + "\n\n" + toolModeHint();
        }

        if (!cfg.allowLlmFetch) return base;
        if (alreadyInjected(original)) return original;

        StringBuilder protocol = new StringBuilder();
        protocol.append(HEADER);
        protocol.append("\n").append(VISIBLE_BASE);
        if (cfg.allowLlmExec) {
            protocol.append("\n").append(EXEC_BLOCK);
            protocol.append("\n").append(osBlock());
        }
        protocol.append("\n").append(WHEN_TO_USE);
        protocol.append("\n").append(PATHS);
        protocol.append("\n").append(EXAMPLES);

        if (base.isEmpty()) return protocol.toString();
        return base + "\n\n" + protocol;
    }
}