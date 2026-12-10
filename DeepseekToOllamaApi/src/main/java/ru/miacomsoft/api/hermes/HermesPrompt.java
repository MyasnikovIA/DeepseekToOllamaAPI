package ru.miacomsoft.api.hermes;

import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.db.DbConnectionInfo;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.AppConfig;

import java.util.List;
import java.util.Locale;

public final class HermesPrompt {

    public static final String TOOL_MODE_MARKER = "[SYSTEM INSTRUCTION: PROXY TOOL MODE]";

    private HermesPrompt() {}

    public static String toolModeHint() {
        String os = System.getProperty("os.name", "").toLowerCase();
        boolean isWin = os.contains("win");
        String osName = System.getProperty("os.name", "?");
        String conn = currentConnectionName();
        String dialect = activeConnectionType();

        StringBuilder sb = new StringBuilder();
        sb.append("\n").append(TOOL_MODE_MARKER).append("\n");
        sb.append("You have access to native JSON tools provided by the client (e.g., Read, Write, Edit, Bash).\n");
        sb.append("For reading, writing, editing files, and running shell commands, ALWAYS use your native JSON tools.\n");
        sb.append("The proxy intercepts your JSON tool calls and executes them securely.\n\n");

        sb.append("OPERATING SYSTEM: ").append(osName).append("\n");
        sb.append(isWin ? "Use Windows commands/paths." : "Use Unix commands/paths.").append("\n\n");

        sb.append("ADDITIONAL PROXY CAPABILITIES:\n");
        sb.append("Your proxy backend also supports special features that are NOT in your native tools.\n");
        sb.append("To use them, emit a text directive at the VERY BEGINNING of your response:\n\n");

        // === БРАУЗЕРНЫЕ ВОЗМОЖНОСТИ ===
        sb.append(jsBlock());

        AppConfig cfg = AppConfig.current();
        if (cfg.allowLlmPython) {
            sb.append("\n").append(pythonBlock());
        }

        String db = dbBlock(conn, dialect);
        if (!db.isEmpty()) sb.append("\n").append(db);

        String mem = memoryBlock();
        if (!mem.isEmpty()) sb.append("\n").append(mem);

        sb.append("\n").append(codeStyleBlock());

        return sb.toString();
    }

    public static boolean alreadyInjected(String systemText) {
        return systemText != null && systemText.contains(TOOL_MODE_MARKER);
    }

    public static String withToolMode(String original) {
        String base = original == null ? "" : original.trim();
        if (alreadyInjected(base)) return original;
        return base.isEmpty()
                ? toolModeHint().trim()
                : base + "\n\n" + toolModeHint();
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

    /**
     * Блок правил для выполнения JavaScript в браузере.
     */
    private static String jsBlock() {
        return String.join("\n",
                "JAVASCRIPT IN THE USER'S BROWSER — CRITICAL:",
                "  You can execute JavaScript in the user's CURRENT browser tab",
                "  via the text directive `[FETCH] js:`.",
                "",
                "  ⚠️  DECISION RULE — READ CAREFULLY:",
                "  When the user says \"the page\", \"this page\", \"the chat\",",
                "  \"the links\", \"the buttons\", \"the table on screen\",",
                "  \"highlight\", \"select\", \"scroll\", \"click\", \"extract\",",
                "  \"count elements\", \"modify the DOM\", etc. —",
                "  THEY MEAN THE PAGE CURRENTLY OPEN IN THEIR BROWSER.",
                "  They do NOT want you to create a new HTML file.",
                "  Use `[FETCH] js:` to run JS against the CURRENT page.",
                "",
                "HOW TO EXECUTE:",
                "  • `[FETCH] js:<code>`     — execute raw JS code (terminates the turn).",
                "  • `[FETCH] js+:<code>`    — execute JS and send the result back to you.",
                "",
                "  ✅ CORRECT:",
                "    [FETCH] js+",
                "    function highlightLinks() {",
                "        document.querySelectorAll('a').forEach(a => a.style.backgroundColor = 'yellow');",
                "    }",
                "    highlightLinks();");
    }

    /**
     * Блок правил для выполнения Python-кода в Jupyter-подобной сессии.
     */
    private static String pythonBlock() {
        return String.join("\n",
                "PYTHON EXECUTION (Jupyter-like session) — CRITICAL:",
                "  You can run Python code in a PERSISTENT session — like cells in Jupyter",
                "  Notebook. The session KEEPS STATE between calls: variables, imported",
                "  modules, defined functions and classes remain available for the next cell.",
                "",
                "HOW TO EXECUTE:",
                "  • `[FETCH] python:<code>`  — execute and return the result to YOU.",
                "  • `[FETCH] python+:<code>` — execute and allow follow-up analysis.",
                "",
                "  For MULTI-LINE code put the ENTIRE block on the lines AFTER the directive:",
                "    [FETCH] python:",
                "    import math",
                "    x = 10",
                "    print(math.sqrt(x))",
                "",
                "WHAT IS NOT PRESERVED:",
                "  • `print(...)` output is NOT sent back to you — only the user sees it.",
                "    To inspect a value, use the LAST EXPRESSION of the cell: its repr()",
                "    is returned as the result. Example:",
                "      [FETCH] python:",
                "      df.shape",
                "    → you will receive `(1000, 15)` as result.",
                "",
                "MANAGING THE SESSION — IMPORTANT:",
                "  • `[FETCH] python:stop`   — STOP the session and free memory.",
                "  • `[FETCH] python:reset`  — RESTART with a FRESH namespace.");
    }

    /**
     * Блок правил оформления кода (SQL, PL/SQL, XML).
     */
    private static String codeStyleBlock() {
        return String.join("\n",
                "\nCODE STYLE & FORMATTING RULES — CRITICAL:",
                "  1. ALL incoming numeric parameters MUST be wrapped in to_number():",
                "     ✓ nAGENT_ID NUMBER(17) := to_number(:pnID);",
                "  2. Variable naming inside `declare`:",
                "     • NUMBER → nUPPER_CASE   • VARCHAR2 → sUPPER_CASE",
                "     • DATE → dUPPER_CASE     • TIMESTAMP → tUPPER_CASE",
                "  3. Use %TYPE for variables referencing table columns.",
                "  4. `declare` is written ONCE at the very beginning.",
                "  5. DML RESTRICTION: NEVER write UPDATE, INSERT, or DELETE directly.",
                "     Use stored procedures/packages instead.",
                "  6. Function/Procedure calls formatting: Align parameters vertically.");
    }

    private static String dbBlock(String conn, String dialect) {
        AppConfig cfg = AppConfig.current();
        if (!cfg.allowLlmDb) return "";

        List<DbConnectionInfo> connections = DbRegistry.list();
        boolean memoryWritable = cfg.allowLlmMemory && cfg.allowLlmMemoryWrite && MemoryService.enabled();
        boolean memoryReadable = cfg.allowLlmMemory && MemoryService.enabled();

        if (connections.isEmpty() && !memoryWritable) return "";

        StringBuilder sb = new StringBuilder();
        sb.append("DATABASES (via `query_database` native tool or `[FETCH] sql:`):\n");
        if (connections.isEmpty()) {
            sb.append("Currently NO database connections are registered.\n");
        } else {
            sb.append("You can run SQL against named database connections:\n");
            for (DbConnectionInfo c : connections) {
                sb.append("  - ").append(c.name).append(" (").append(c.effectiveType()).append(")\n");
            }
        }

        if (memoryWritable) {
            sb.append("\nTO ADD A CONNECTION PERMANENTLY:\n");
            sb.append("  Use `remember_memory` tool or `[FETCH] remember:<name> db_connection = jdbc:<url> user=<u> password=<p>`\n");
        }

        sb.append("\nSQL DIALECT RULES:\n");
        sb.append(dialectRules(dialect)).append("\n");

        sb.append("\nEXECUTABLE SQL FORMATTING:\n");
        sb.append("  When you provide an SQL query for the user, format it as:\n");
        sb.append("  ```text\n  sql:").append(conn).append(" ").append(firstRowsExample(dialect)).append("\n  ```\n");

        if (!cfg.allowLlmDbWrite) {
            sb.append("\nYou are RESTRICTED to read-only SELECT/SHOW/DESCRIBE-style queries.\n");
        }
        return sb.toString();
    }

    private static String dialectRules(String type) {
        String t = type == null ? "" : type.toLowerCase(Locale.ROOT);
        switch (t) {
            case "oracle":
                return String.join("\n",
                        "  Active database: ORACLE.",
                        "  • Row limiting: `WHERE ROWNUM <= N` or `FETCH FIRST N ROWS ONLY`.",
                        "  • Case-insensitive match: `UPPER(col) LIKE UPPER('%x%')`.",
                        "  • String concat: `||`. Boolean: `NUMBER(1)` with 0/1.",
                        "  • NULL fallback: `NVL(col, default)` or `COALESCE(...)`.");
            case "postgresql":
                return String.join("\n",
                        "  Active database: POSTGRESQL.",
                        "  • Row limiting: `LIMIT N` or `FETCH FIRST N ROWS ONLY`.",
                        "  • Case-insensitive match: `ILIKE` or `LOWER(col) LIKE LOWER('%x%')`.",
                        "  • NULL fallback: `COALESCE(...)`. `NVL` is NOT supported.");
            case "sqlite":
                return String.join("\n",
                        "  Active database: SQLITE.",
                        "  • Row limiting: `LIMIT N`.",
                        "  • Case-insensitive match: `LIKE` (ASCII) or `UPPER()`.",
                        "  • NULL fallback: `IFNULL(col, default)`.");
            default:
                return "  Active database type: UNKNOWN. Use ANSI SQL.";
        }
    }

    private static String firstRowsExample(String type) {
        String t = type == null ? "" : type.toLowerCase(Locale.ROOT);
        switch (t) {
            case "oracle": return "SELECT * FROM users WHERE ROWNUM <= 20";
            case "postgresql": return "SELECT * FROM users LIMIT 20";
            case "sqlite": return "SELECT * FROM users LIMIT 20";
            default: return "SELECT * FROM users FETCH FIRST 20 ROWS ONLY";
        }
    }

    private static String memoryBlock() {
        AppConfig cfg = AppConfig.current();
        if (!cfg.allowLlmMemory) return "";
        if (!MemoryService.enabled()) return "";

        StringBuilder sb = new StringBuilder();
        sb.append("LONG-TERM MEMORY:\n");
        sb.append("You have a `recall_memory` native tool (or `[FETCH] recall:` directive).\n");
        sb.append("  - `recall:key:<name>` — exact key lookup\n");
        sb.append("  - `recall:search:<query>` — semantic search\n");

        if (cfg.allowLlmMemoryWrite) {
            sb.append("You can store data via `remember_memory` tool or `[FETCH] remember:<key> [<category>] = <value>`.\n");
            sb.append("Categories: `text`, `command`, `db_connection`, `named_directory`, `js_script`.\n");
        }
        return sb.toString();
    }
}