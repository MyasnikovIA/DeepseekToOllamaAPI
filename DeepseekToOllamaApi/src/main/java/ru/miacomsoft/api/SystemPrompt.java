package ru.miacomsoft.api;

/**
 * Системный промпт с блоком [FETCH-PROTOCOL], объясняющим LLM:
 *   - 5 типов директив;
 *   - разницу "в хранилище" (read:/readdir:/curl:) vs "в диалог" (exec:/show:);
 *   - когда какой пользоваться;
 *   - правила путей.
 *
 * exec:-секция и show:-секция включаются только при allow_llm_exec=true.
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
            "   commands only (`ls -la`, `cat file`, `ps aux`, `git log`, `ss -tlnp`,",
            "   `systemctl status nginx`). Do NOT use exec: to modify files, restart",
            "   services, install packages, or run destructive commands unless the human",
            "   user explicitly asked you to. exec: is NON-INTERACTIVE — stdin is closed,",
            "   so sudo/ssh/editors will fail. For interactive commands, the human user",
            "   must run them manually with `sh:<cmd>`.");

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
            "  [FETCH] exec:ss -tlnp",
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
        } else {
            // Без exec:/show: — LLM не знает про них; даже если выдаст — отклонятся.
        }
        protocol.append("\n").append(PATHS);
        protocol.append("\n").append(EXAMPLES);

        String base = original == null ? "" : original.trim();
        if (base.isEmpty()) return protocol.toString();
        return base + "\n\n" + protocol;
    }
}