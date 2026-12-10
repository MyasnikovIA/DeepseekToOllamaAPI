package ru.miacomsoft.api.anthropic;

import ru.miacomsoft.api.db.DbConnectionInfo;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.AppConfig;
import ru.miacomsoft.api.core.RuntimeState;

import java.util.List;
import java.util.Locale;

public final class AnthropicPrompt {

    public static final String FETCH_PROTOCOL_MARKER = "[FETCH-PROTOCOL]";

    private AnthropicPrompt() {}

    public static boolean alreadyInjected(String systemText) {
        return systemText != null && systemText.contains(FETCH_PROTOCOL_MARKER);
    }

    public static String fetchProtocol(String original) {
        AppConfig cfg = AppConfig.current();
        String base = original == null ? "" : original.trim();

        if (!cfg.allowLlmFetch) return base;
        if (alreadyInjected(original)) return original;

        String conn = currentConnectionName();
        String dialect = activeConnectionType();

        StringBuilder protocol = new StringBuilder();
        protocol.append("\n").append(FETCH_PROTOCOL_MARKER).append("\n");
        protocol.append("You can request additional context before answering. Use this when the\n");
        protocol.append("user's question depends on content you do not currently have.\n");
        protocol.append("Emit directives on their own lines, each starting with `[FETCH]`.\n\n");

        protocol.append("=== CONTEXT & FILES ===\n");
        protocol.append("  [FETCH] read:<path>            — load a text file into YOUR context\n");
        protocol.append("  [FETCH] readdir:<path>         — load all text files in a dir (recursive)\n");
        protocol.append("  [FETCH] show:<path>            — read a file AND display it to the user\n");
        protocol.append("  [FETCH] grep:<text> [in <path>]— search for text in files\n");
        protocol.append("  [FETCH] write:<path> \\n <code> — CREATE/OVERWRITE a file. Content starts on the NEXT line.\n");
        protocol.append("  [FETCH] delete:<path>          — delete a file or empty directory\n");
        protocol.append("  [FETCH] curl:<curl-args>       — fetch via system curl\n");

        if (cfg.allowLlmExec) {
            protocol.append("  [FETCH] exec:<shell-command>   — run a non-interactive shell command (stdin closed)\n");
        }

        protocol.append("\nPath rules: `rel/path` = workspace, `/abs` = absolute, `@name/path` = named dir, `@rel` = last read dir.\n");

        protocol.append("\n").append(htmlPreviewBlock());
        protocol.append("\n").append(jsBlock());

        if (cfg.allowLlmPython) {
            protocol.append("\n").append(pythonBlock());
        }

        String db = dbBlock(conn, dialect);
        if (!db.isEmpty()) protocol.append("\n").append(db);

        String mem = memoryBlock();
        if (!mem.isEmpty()) protocol.append("\n").append(mem);

        if (cfg.allowLlmWrite) {
            protocol.append("\n").append(workspaceBlock(cfg.workspaceDir));
        }

        protocol.append("\n").append(codeStyleBlock());
        protocol.append("\n[/FETCH-PROTOCOL]");

        if (base.isEmpty()) return protocol.toString();
        return base + "\n\n" + protocol;
    }

    private static String currentConnectionName() {
        String last = RuntimeState.getLastDbConnection();
        if (last != null && !last.isBlank()) return last;
        List<DbConnectionInfo> list = DbRegistry.list();
        if (!list.isEmpty()) return list.get(0).name;
        return "<name>";
    }

    private static String activeConnectionType() {
        String last = RuntimeState.getLastDbConnection();
        if (last != null && !last.isBlank()) {
            DbConnectionInfo info = DbRegistry.get(last);
            if (info != null) return info.effectiveType();
        }
        List<DbConnectionInfo> list = DbRegistry.list();
        if (!list.isEmpty()) return list.get(0).effectiveType();
        return "";
    }

    private static String workspaceBlock(String workspaceDir) {
        return String.join("\n",
                "=== WORKSPACE & FILE CREATION ===",
                "  • If you create a file with a RELATIVE path (e.g., `write:src/Main.java`), it will be",
                "    created inside: `" + workspaceDir + "`.",
                "  • CRITICAL: When using `[FETCH] write:`, output the ENTIRE file content in one go.",
                "  • DO NOT abbreviate, DO NOT use placeholders like `...` or `// rest of code`.",
                "  • Failure to provide the full content will result in a broken file on disk.");
    }

    private static String htmlPreviewBlock() {
        return String.join("\n",
                "=== INTERACTIVE HTML ===",
                "  You can output a live HTML page using a standard markdown block:",
                "    ```html",
                "    <!DOCTYPE html><html>... your page ...</html>",
                "    ```",
                "  The client renders this in a sandboxed iframe and executes JavaScript inside it.",
                "  Use this for calculators, charts, forms, or widgets. Do NOT use [FETCH] for this.");
    }

    private static String jsBlock() {
        return String.join("\n",
                "=== BROWSER JAVASCRIPT ===",
                "  You can execute JavaScript in the user's CURRENT browser tab via `[FETCH] js:`.",
                "  Use this when the user says \"this page\", \"highlight\", \"click\", \"extract\", \"modify DOM\".",
                "  ❌ WRONG: \"highlight links\" -> [FETCH] write:page.html",
                "  ✅ RIGHT: \"highlight links\" -> [FETCH] js:<code>",
                "  Forms: `[FETCH] js:<code>` (terminates turn) or `[FETCH] js+:<code>` (returns result to you).",
                "  Put the entire script (definitions + execution) under the directive.");
    }

    private static String pythonBlock() {
        return String.join("\n",
                "=== PYTHON (Jupyter-like session) ===",
                "  You can run Python in a persistent session via `[FETCH] python:` or `[FETCH] python+:`.",
                "  State (variables, imports) is preserved between calls.",
                "  Multi-line code must go on the lines AFTER the directive.",
                "  To return a value to you, use the LAST EXPRESSION of the cell (its repr() is returned).",
                "  Manage: `[FETCH] python:stop` (kill), `[FETCH] python:reset` (restart).");
    }

    private static String codeStyleBlock() {
        return String.join("\n",
                "\n=== CODE STYLE RULES ===",
                "  1. Numeric params MUST be wrapped in `to_number()`.",
                "  2. Variables: n (NUMBER), s (VARCHAR2), d (DATE), t (TIMESTAMP), sr (SYS_REFCURSOR).",
                "  3. Use `%TYPE` for variables referencing table columns.",
                "  4. DML RESTRICTION: NEVER write UPDATE/INSERT/DELETE directly. Use stored procedures.",
                "  5. Function calls: Align parameters vertically on new lines.");
    }

    private static String dbBlock(String conn, String dialect) {
        AppConfig cfg = AppConfig.current();
        if (!cfg.allowLlmDb) return "";

        List<DbConnectionInfo> connections = DbRegistry.list();
        boolean memoryWritable = cfg.allowLlmMemory && cfg.allowLlmMemoryWrite && MemoryService.enabled();
        boolean memoryReadable = cfg.allowLlmMemory && MemoryService.enabled();

        if (connections.isEmpty() && !memoryWritable) return "";

        StringBuilder sb = new StringBuilder();
        sb.append("=== DATABASES ===\n");
        sb.append("Use `[FETCH] sql:").append(conn).append(" <QUERY>` to query.\n");

        if (!connections.isEmpty()) {
            sb.append("Available connections:\n");
            for (DbConnectionInfo c : connections) {
                sb.append("  - ").append(c.name).append(" (").append(c.effectiveType()).append(")\n");
            }
        }

        if (memoryWritable) {
            sb.append("\nTo add a new connection: `[FETCH] remember:<name> db_connection = jdbc:<url> user=<u> password=<p>`.\n");
        }

        sb.append("\nDIALECT: ").append(dialectRules(dialect)).append("\n");

        sb.append("\nEXECUTABLE SQL FORMAT:\n");
        sb.append("Provide copy-pasteable SQL in a ```text block: `sql:").append(conn).append(" <QUERY>`\n");

        if (!cfg.allowLlmDbWrite) {
            sb.append("You are RESTRICTED to read-only SELECT/SHOW/DESCRIBE queries.\n");
        }
        return sb.toString();
    }

    private static String dialectRules(String type) {
        String t = type == null ? "" : type.toLowerCase(Locale.ROOT);
        switch (t) {
            case "oracle":
                return "ORACLE. Use ROWNUM or FETCH FIRST. Concat: `||`. NULL: `NVL()`. No LIMIT, no ILIKE.";
            case "postgresql":
                return "POSTGRESQL. Use LIMIT. Concat: `||`. NULL: `COALESCE()`. Use ILIKE for case-insensitive.";
            case "sqlite":
                return "SQLITE. Use LIMIT. NULL: `IFNULL()`. Use UPPER() for case-insensitive.";
            default:
                return "ANSI SQL. Use FETCH FIRST, COALESCE, and standard syntax.";
        }
    }

    private static String memoryBlock() {
        AppConfig cfg = AppConfig.current();
        if (!cfg.allowLlmMemory) return "";
        if (!MemoryService.enabled()) return "";

        StringBuilder sb = new StringBuilder();
        sb.append("=== LONG-TERM MEMORY ===\n");
        sb.append("Retrieve: `[FETCH] recall:key:<name>` or `[FETCH] recall:search:<query>`.\n");
        if (cfg.allowLlmMemoryWrite) {
            sb.append("Store: `[FETCH] remember:<key> [<category>] = <value>`.\n");
            sb.append("Categories: `db_connection` (auto-registers), `named_directory`, `js_script`, `command`, `text`.\n");
        }
        return sb.toString();
    }
}