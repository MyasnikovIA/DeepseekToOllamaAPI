package ru.miacomsoft.api.anthropic;

import ru.miacomsoft.api.db.DbConnectionInfo;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.core.RuntimeState;

import java.util.List;

/**
 * Anthropic-промпт: [FETCH-PROTOCOL] — инструкция использовать текстовые
 * директивы [FETCH] read:/readdir:/curl:/exec:/show:/grep:/sql: для запроса
 * дополнительного контекста перед ответом.
 *
 * Используется, когда клиент НЕ передаёт tools[] (то есть не просит
 * нативные JSON tool-calls — см. HermesPrompt в пакете hermes).
 *
 * Весь видимый текст протокола (HEADER, VISIBLE_BASE, EXEC_BLOCK,
 * WHEN_TO_USE, PATHS, EXAMPLES) и osBlock() живут здесь, в anthropic-пакете.
 * dbBlock() добавляется динамически, если включён allow_llm_db и есть
 * зарегистрированные подключения.
 */
public final class AnthropicPrompt {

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
            "     [FETCH] sql:<name> <SELECT ...>— run a SQL query against a named DB connection");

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
            "     • sql:  — when you need data from a relational database (see DATABASES below).",
            "     • exec: (if available) — when you need to inspect runtime state.",
            "     • If you just need to list files, use `exec:dir <path>` (Windows) or `exec:ls -la <path>` (Unix).");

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
            "  [FETCH] sql:prod SELECT id, name FROM users WHERE id = 42",
            "",
            "If you do not need additional context, answer normally and do NOT emit any",
            "[FETCH] directives.",
            "[/FETCH-PROTOCOL]");

    private AnthropicPrompt() {}

    /** true, если system-промпт уже содержит [FETCH-PROTOCOL] — повторно не вставляем. */
    public static boolean alreadyInjected(String systemText) {
        return systemText != null && systemText.contains(FETCH_PROTOCOL_MARKER);
    }

    /**
     * Возвращает original + блок [FETCH-PROTOCOL], если allow_llm_fetch=true.
     * Если original уже содержит маркер — возвращает original без изменений.
     */
    public static String fetchProtocol(String original) {
        AppConfig cfg = AppConfig.current();
        String base = original == null ? "" : original.trim();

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

        String db = dbBlock();
        if (!db.isEmpty()) {
            protocol.append("\n").append(db);
        }

        protocol.append("\n").append(EXAMPLES);

        if (base.isEmpty()) return protocol.toString();
        return base + "\n\n" + protocol;
    }

    /**
     * Блок DATABASES — перечисляет доступные именованные подключения и
     * пример вызова через [FETCH] sql:<name> <query>.
     * Пустая строка, если allow_llm_db=false или нет подключений.
     */
    private static String dbBlock() {
        AppConfig cfg = AppConfig.current();
        if (!cfg.allowLlmDb) return "";

        List<DbConnectionInfo> connections = DbRegistry.list();
        if (connections.isEmpty()) return "";

        StringBuilder sb = new StringBuilder();
        sb.append("\nDATABASES (read-only query access via [FETCH]):\n");
        sb.append("You may run SQL against named database connections:\n");
        sb.append("  [FETCH] sql:<connection-name> <SQL query>\n");
        sb.append("Example: [FETCH] sql:prod SELECT id, name FROM users WHERE id = 42\n");
        sb.append("Available connections:\n");
        for (DbConnectionInfo c : connections) {
            sb.append("  - ").append(c.name)
                    .append(" (").append(c.effectiveType()).append(")\n");
        }
        if (!cfg.allowLlmDbWrite) {
            sb.append("You are RESTRICTED to read-only SELECT/SHOW/DESCRIBE-style queries. ")
                    .append("INSERT/UPDATE/DELETE/DDL will be rejected.\n");
        } else {
            sb.append("Write queries (INSERT/UPDATE/DELETE/DDL) are ALLOWED — use with caution.\n");
        }
        sb.append("Result is injected as an `=== SQL START/END ===` block with columns and rows.");
        return sb.toString();
    }

    /** Блок SHELL ENVIRONMENT — только для fetch-protocol (в tool-mode свой формат). */
    private static String osBlock() {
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
}