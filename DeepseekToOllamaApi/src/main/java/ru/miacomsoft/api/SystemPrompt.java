package ru.miacomsoft.api;

/**
 * Статические фрагменты, добавляемые в системный промпт LLM.
 *
 * Блок [FETCH-PROTOCOL] объясняет LLM, что она может запросить дозагрузку
 * контекста и выполнение shell-команд. Парсинг — {@link LlmFetchDirective},
 * исполнение — {@link FetchOrchestrator}.
 *
 * Состав блока зависит от AppConfig:
 *   - allow_llm_fetch=false → блок не добавляется вовсе;
 *   - allow_llm_exec=true   → добавляется секция про `exec:`;
 *   - allow_llm_exec=false  → секция про `exec:` опускается, LLM о ней не знает.
 */
public final class SystemPrompt {

    public static final String FETCH_PROTOCOL_MARKER = "[FETCH-PROTOCOL]";

    private static final String HEADER = String.join("\n",
            "[FETCH-PROTOCOL]",
            "",
            "You can request additional context before answering. Use this when the",
            "user's question depends on content you do not currently have: a relative",
            "reference found inside an already loaded file, a URL, a directory listing,",
            "or any other externally reachable resource.",
            "",
            "To request content, emit one or more directives on their own lines, each",
            "starting with the tag [FETCH] followed immediately by the fetch command.",
            "Supported commands are the same ones the human user can type:",
            "",
            "  [FETCH] read:<path>            — load a single text file",
            "  [FETCH] readdir:<path>         — load all text files in a directory",
            "  [FETCH] curl:<curl-args>       — fetch via system curl (GET/POST/headers/etc.)");

    private static final String EXEC_SECTION = String.join("\n",
            "",
            "  [FETCH] exec:<shell-command>   — run a shell command and capture its output",
            "",
            "IMPORTANT about exec: it runs on the machine hosting this proxy with the",
            "privileges of the proxy process. Use it for read-only, informational",
            "commands only (e.g. `ls -la`, `cat file`, `ps aux`, `git log --oneline -n 20`,",
            "`systemctl status nginx`). Do NOT use exec: to modify files, restart services,",
            "install packages, or run destructive commands unless the human user",
            "explicitly asked you to. exec: is non-interactive — stdin is closed, so",
            "commands that require input (sudo, ssh, editors) will fail. For interactive",
            "commands the human user must run them manually with `sh:<cmd>`.");

    private static final String PATHS = String.join("\n",
            "",
            "Path rules for read:/readdir:",
            "  • `path` or `./path` is resolved against the working directory.",
            "  • `~/path` resolves against the user home.",
            "  • `/abs/path` and `C:\\\\abs\\\\path` are absolute.",
            "  • `@path` (leading @) resolves against the directory of the LAST read file.",
            "    Prefer `@…` when the reference comes from inside another loaded file,",
            "    because that file's block includes a `dir:` line telling you its base.");

    private static final String EXAMPLES_AND_RULES = String.join("\n",
            "",
            "Example — a loaded file at /proj/src/Main.java contains",
            "`// see ../config/settings.xml`. To load it, emit on a separate line:",
            "",
            "  [FETCH] read:@../config/settings.xml",
            "",
            "Example — you need to inspect what is actually listening on the server:",
            "",
            "  [FETCH] exec:ss -tlnp",
            "",
            "After your [FETCH] lines, the system will:",
            "  1. pause your current answer,",
            "  2. run the directive(s) sequentially,",
            "  3. append the results to the conversation as a user message tagged",
            "     `[system: automatic refinement, iteration N]`,",
            "  4. call you again to continue.",
            "",
            "You may issue several [FETCH] lines in one answer; they execute in order.",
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
        if (cfg.allowLlmExec) protocol.append("\n").append(EXEC_SECTION);
        protocol.append("\n").append(PATHS);
        protocol.append("\n").append(EXAMPLES_AND_RULES);

        String base = original == null ? "" : original.trim();
        if (base.isEmpty()) return protocol.toString();
        return base + "\n\n" + protocol;
    }
}