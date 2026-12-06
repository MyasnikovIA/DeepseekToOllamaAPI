package ru.miacomsoft.api.anthropic;

import ru.miacomsoft.api.db.DbConnectionInfo;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.core.RuntimeState;

import java.util.List;

/**
 * Anthropic-промпт: [FETCH-PROTOCOL] — инструкция использовать текстовые
 * директивы [FETCH] read:/readdir:/curl:/exec:/show:/grep:/sql:/recall:
 * для запроса дополнительного контекста перед ответом.
 *
 * Используется, когда клиент НЕ передаёт tools[] (то есть не просит
 * нативные JSON tool-calls — см. HermesPrompt в пакете hermes).
 *
 * Блоки DATABASES и LONG-TERM MEMORY добавляются динамически, если
 * включены соответствующие разрешения (allow_llm_db / allow_llm_memory)
 * и в системе есть, что показать (DbRegistry не пуст / MemoryService активен).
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
            "     [FETCH] sql:<name> <SELECT ...>— run a SQL query against a named DB connection",
            "     [FETCH] recall:key:<name>      — read an entry from long-term memory",
            "     [FETCH] recall:search:<query>  — semantic search in long-term memory");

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
            "     • recall:key:<name> / recall:search:<query> — when the user asks about",
            "       something that may be stored in the long-term memory (see MEMORY below).",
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
            "  [FETCH] recall:key:prod-db",
            "  [FETCH] recall:search:connection parameters for staging",
            "",
            "If you do not need additional context, answer normally and do NOT emit any",
            "[FETCH] directives.",
            "[/FETCH-PROTOCOL]");

    private AnthropicPrompt() {}

    public static boolean alreadyInjected(String systemText) {
        return systemText != null && systemText.contains(FETCH_PROTOCOL_MARKER);
    }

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
        if (!db.isEmpty()) protocol.append("\n").append(db);

        String mem = memoryBlock();
        if (!mem.isEmpty()) protocol.append("\n").append(mem);

        protocol.append("\n").append(EXAMPLES);

        if (base.isEmpty()) return protocol.toString();
        return base + "\n\n" + protocol;
    }

    /**
     * Блок DATABASES — перечисляет доступные именованные подключения
     * (с указанием источника), объясняет, как создать новое подключение,
     * если его ещё нет, и чем отличаются «постоянное» (memory) и «на сессию»
     * (runtime) хранилища.
     *
     * Пустая строка, если allow_llm_db=false или нет подключений и нет
     * возможности создать их через память.
     */
    private static String dbBlock() {
        AppConfig cfg = AppConfig.current();
        if (!cfg.allowLlmDb) return "";

        List<DbConnectionInfo> connections = DbRegistry.list();
        boolean memoryWritable = cfg.allowLlmMemory && cfg.allowLlmMemoryWrite
                && MemoryService.enabled();
        boolean memoryReadable = cfg.allowLlmMemory && MemoryService.enabled();

        // Если нет ни подключений, ни возможности создать их через память —
        // нет смысла вообще показывать блок.
        if (connections.isEmpty() && !memoryWritable) return "";

        StringBuilder sb = new StringBuilder();
        sb.append("\nDATABASES (query access via [FETCH] sql:<name> <query>):\n");

        if (connections.isEmpty()) {
            sb.append("Currently NO database connections are registered. ");
        } else {
            sb.append("You may run SQL against named database connections. ");
        }
        sb.append("Example: [FETCH] sql:prod SELECT id, name FROM users WHERE id = 42\n");

        if (!connections.isEmpty()) {
            sb.append("Available connections (source is where the entry comes from):\n");
            for (DbConnectionInfo c : connections) {
                sb.append("  - ").append(c.name)
                        .append(" (").append(c.effectiveType()).append(")")
                        .append(" [source=").append(c.source.isEmpty() ? "?" : c.source).append("]\n");
            }
            sb.append("Source legend:\n");
            sb.append("  • config  — declared in config.json → \"db_connections\".\n");
            sb.append("  • memory  — stored in long-term memory (category=db_connection); ")
                    .append("survives proxy restarts.\n");
            sb.append("  • runtime — added with `db: add ...` during this session only.\n");
        }

        // Как создать подключение, если нужного нет
        sb.append("\nIF YOU NEED A CONNECTION THAT IS NOT IN THE LIST:\n");
        if (memoryWritable) {
            sb.append("  You have WRITE access to long-term memory (`allow_llm_memory_write=true`).\n");
            sb.append("  Create it PERMANENTLY (survives restarts) with:\n");
            sb.append("    [FETCH] remember:<name> db_connection = jdbc:<url> user=<u> password=<p> [type=<t>]\n");
            sb.append("  Example:\n");
            sb.append("    [FETCH] remember:staging db_connection = jdbc:postgresql://stg.local:5432/app user=app password=s3cr3t\n");
            sb.append("  After that you can immediately query it with `[FETCH] sql:staging SELECT ...`.\n");
        } else if (memoryReadable) {
            sb.append("  You have READ-ONLY access to long-term memory ")
                    .append("(`allow_llm_memory_write=false`).\n")
                    .append("  You CANNOT store new connections yourself. Ask the human user to run:\n")
                    .append("    memory: remember <name> db_connection = jdbc:<url> user=<u> password=<p>\n")
                    .append("  Or, for a session-only connection:\n")
                    .append("    db: add <name> <type> <url> user=<u> password=<p>\n");
        } else {
            sb.append("  You have NO access to long-term memory. Ask the human user to create the connection:\n")
                    .append("    memory: remember <name> db_connection = jdbc:<url> user=<u> password=<p>\n")
                    .append("  (or, for a session-only connection, `db: add <name> <type> <url> ...`).\n");
        }

        if (!cfg.allowLlmDbWrite) {
            sb.append("\nYou are RESTRICTED to read-only SELECT/SHOW/DESCRIBE-style queries. ")
                    .append("INSERT/UPDATE/DELETE/DDL will be rejected.\n");
        } else {
            sb.append("\nWrite queries (INSERT/UPDATE/DELETE/DDL) are ALLOWED — use with caution.\n");
        }
        sb.append("Query result is injected as an `=== SQL START/END ===` block with columns and rows.");
        return sb.toString();
    }

    /**
     * Блок LONG-TERM MEMORY — описывает директивы recall: и (если разрешено)
     * remember:. Упоминаем, что через remember можно создавать и подключения
     * к БД (category=db_connection) — тогда они восстановятся при старте.
     */
    private static String memoryBlock() {
        AppConfig cfg = AppConfig.current();
        if (!cfg.allowLlmMemory) return "";
        if (!MemoryService.enabled()) return "";

        StringBuilder sb = new StringBuilder();
        sb.append("\nLONG-TERM MEMORY (key→value + semantic search):\n");
        sb.append("The user and you can store key→value entries in a persistent memory. ");
        sb.append("You may retrieve entries when they might contain the answer:\n");
        sb.append("  [FETCH] recall:key:<name>        — exact key lookup\n");
        sb.append("  [FETCH] recall:search:<query>    — semantic (embedding) search, top-K\n");
        sb.append("  [FETCH] recall:<query>           — same as recall:search:<query>\n");
        sb.append("  [FETCH] recall:file:key:<name>   — dump into a file (marked as long-term-memory)\n");
        sb.append("  [FETCH] recall:file:search:<query>\n");
        sb.append("Entries may hold plain text, notes, or executable instructions such as DB connection parameters, ");
        sb.append("configuration snippets, command templates.\n");
        if (cfg.allowLlmMemoryWrite) {
            sb.append("You may also STORE new entries with a directive on its own line:\n");
            sb.append("  [FETCH] remember:<key> = <value>\n");
            sb.append("  [FETCH] remember:<key> <category> = <value>\n");
            sb.append("Typical categories: \"text\" (default), \"command\", \"db_connection\".\n");
            sb.append("Category `db_connection` additionally auto-registers the value in the ");
            sb.append("database registry (see DATABASES block above). Value format for that case: ");
            sb.append("`jdbc:<url> user=<u> password=<p> [type=<oracle|postgresql|sqlite>]`.\n");
            sb.append("Writes are permitted by config (`allow_llm_memory_write=true`).\n");
        } else {
            sb.append("Write to memory is DISABLED for you (`allow_llm_memory_write=false`); ")
                    .append("only the user can add entries via `memory: remember ...`.\n");
        }
        sb.append("Recall result is injected as an `=== MEMORY START/END ===` block with source, timestamps and entries. ");
        sb.append("Remember result is injected as `=== MEMORY-WRITE START/END ===`.");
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