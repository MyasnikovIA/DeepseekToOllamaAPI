package ru.miacomsoft.api.hermes;

import ru.miacomsoft.api.core.RuntimeState;
import ru.miacomsoft.api.db.DbConnectionInfo;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.AppConfig;

import java.util.List;
import java.util.Locale;

public final class HermesPrompt {

    public static final String TOOL_MODE_MARKER = "[SYSTEM INSTRUCTION: TOOL MODE]";

    private HermesPrompt() {}

    public static String toolModeHint() {
        String os = System.getProperty("os.name", "").toLowerCase();
        boolean isWin = os.contains("win");
        String osName = System.getProperty("os.name", "?");
        String conn = currentConnectionName();
        String dialect = activeConnectionType();

        String ex1 = isWin
                ? "{\"tool\": \"execute_command\", \"args\": [\"dir\", \"C:\\\\!del\"]}"
                : "{\"tool\": \"execute_command\", \"args\": [\"ls\", \"-la\", \"/tmp\"]}";
        String ex2 = isWin
                ? "{\"tool\": \"list_directory\", \"args\": {\"path\": \"C:\\\\!del\"}}"
                : "{\"tool\": \"list_directory\", \"args\": {\"path\": \"/tmp\"}}";

        StringBuilder sb = new StringBuilder();
        sb.append(String.join("\n",
                "",
                TOOL_MODE_MARKER,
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
                ex2,
                "",
                "ACTIVE database connection name for examples: `" + conn + "`"));

        // === БРАУЗЕРНЫЕ ВОЗМОЖНОСТИ — ВЫШЕ РАБОТЫ С ФАЙЛАМИ ===
        sb.append("\n").append(jsBlock());

        AppConfig cfg = AppConfig.current();
        if (cfg.allowLlmPython) {
            sb.append("\n").append(pythonBlock());
        }

        String db = dbBlock(conn, dialect);
        if (!db.isEmpty()) sb.append("\n").append(db);

        String mem = memoryBlock();
        if (!mem.isEmpty()) sb.append("\n").append(mem);

        if (cfg.allowLlmWrite) {
            sb.append("\n").append(workspaceBlock());
        }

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
     * Блок правил для создания и удаления файлов.
     */
    private static String workspaceBlock() {
        AppConfig cfg = AppConfig.current();
        return String.join("\n",
                "FILE CREATION & WORKSPACE — IMPORTANT:",
                "  • You have the ability to CREATE and DELETE files using text directives",
                "    `[FETCH] write:<path>` and `[FETCH] delete:<path>`. (These are NOT native JSON tools.)",
                "  • If you create a file with a RELATIVE path (e.g., `[FETCH] write:src/Main.java`), it will be",
                "    created inside the WORKSPACE directory: `" + cfg.workspaceDir + "`.",
                "  • To place a file in a specific directory (e.g., 'web content'), use a NAMED DIRECTORY",
                "    if one is available (e.g., `[FETCH] write:@web/index.html`).",
                "",
                "CRITICAL RULE FOR FILE CREATION:",
                "  • When you create a file using `[FETCH] write:`, you MUST output the ENTIRE file content in one go.",
                "  • DO NOT abbreviate, DO NOT use placeholders like `...`, `// rest of code here`, `/* ... */`, `<truncated>`, or any other shorthand.",
                "  • The file will be saved EXACTLY as you write it. If the file is long, output it fully — even if it takes many tokens.",
                "  • Failure to provide the full content will result in a broken file on the user's disk.",
                "",
                "Example of a valid file creation:",
                "  [FETCH] write:src/Main.java",
                "  public class Main {",
                "      public static void main(String[] args) {",
                "          System.out.println(\"Hello\");",
                "      }",
                "  }");
    }

    /**
     * Блок правил для выполнения JavaScript в браузере.
     * ВАЖНО: должен идти в промпте ВЫШЕ workspaceBlock(), иначе LLM
     * выбирает write: вместо js: для задач «изменить страницу».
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
                "  ❌ WRONG:  user says \"highlight links\" → [FETCH] write:page.html",
                "  ✅ RIGHT:  user says \"highlight links\" → [FETCH] js:<code>",
                "",
                "HOW TO EXECUTE:",
                "  • `[FETCH] js:<code>`     — execute raw JS code (terminates the turn).",
                "  • `[FETCH] js+:<code>`    — execute JS and send the result back to you.",
                "",
                "CRITICAL RULE FOR DEFINING FUNCTIONS:",
                "  If you need to define a function and then execute it, put",
                "  the ENTIRE code (function definition + the call) INSIDE the directive.",
                "  Do NOT split: the ```javascript block is just text, not executed.",
                "",
                "  ✅ CORRECT:",
                "    [FETCH] js+",
                "    function highlightLinks() {",
                "        document.querySelectorAll('a').forEach(a => a.style.backgroundColor = 'yellow');",
                "    }",
                "    highlightLinks();",
                "",
                "  ❌ INCORRECT (the function is not defined when js: runs):",
                "    [FETCH] js+highlightLinks()",
                "    ```javascript",
                "    function highlightLinks() { ... }",
                "    ```",
                "",
                "USING SAVED SCRIPTS:",
                "  • SAVE (code goes on the NEXT lines):",
                "    [FETCH] js:save <script_name> <description>",
                "    <your_js_code_here>",
                "  • EXECUTE a saved script:",
                "    [FETCH] js:<script_name>",
                "  • LIST saved scripts:",
                "    [FETCH] js:list",
                "  • DELETE a script:",
                "    [FETCH] js:delete <script_name>",
                "");
    }

    /**
     * Блок правил для выполнения Python-кода в Jupyter-подобной сессии.
     * ВАЖНО: должен идти в промпте ВЫШЕ workspaceBlock() (рядом с jsBlock),
     * иначе LLM выбирает write:script.py вместо python: для задач
     * «посчитай / разбери / построй график».
     */
    private static String pythonBlock() {
        return String.join("\n",
                "PYTHON EXECUTION (Jupyter-like session) — CRITICAL:",
                "  You can run Python in a PERSISTENT session — like cells in Jupyter",
                "  Notebook. The session KEEPS STATE between calls: variables, imported",
                "  modules, defined functions, open files — all remain available for the",
                "  next cell.",
                "",
                "HOW TO EXECUTE (two forms):",
                "  • `[FETCH] python:<code>`  — execute; the result is returned to YOU (LLM).",
                "  • `[FETCH] python+:<code>` — same, but the assistant turn continues with",
                "                               the result available for the next iteration.",
                "",
                "  There is ALSO a native JSON tool `execute_python` that does the same:",
                "    {\"tool\": \"execute_python\", \"args\": {\"code\": \"print(1+1)\"}}",
                "  Prefer `execute_python` when you want structured args; use",
                "  `[FETCH] python:` when you need full multiline verbatim code.",
                "",
                "  For MULTILINE code put the ENTIRE script on the lines AFTER the directive:",
                "",
                "    [FETCH] python:",
                "    import math",
                "    x = 10",
                "    print(math.sqrt(x))",
                "",
                "  ⚠️  IMPORTANT: use ONLY ONE form per call. Do NOT split",
                "  `[FETCH] python:foo()` from a ```python block — the ```python block",
                "  is just TEXT, it is NOT executed. Put the whole script under the directive.",
                "",
                "  ✅ CORRECT:",
                "    [FETCH] python:",
                "    def fib(n):",
                "        a, b = 0, 1",
                "        for _ in range(n):",
                "            yield a",
                "            a, b = b, a + b",
                "    print(list(fib(10)))",
                "",
                "  ❌ INCORRECT (the function is NOT defined when python: runs):",
                "    [FETCH] python:print(list(fib(10)))",
                "    ```python",
                "    def fib(n): ...",
                "    ```",
                "",
                "WHAT IS PRESERVED BETWEEN CALLS:",
                "  • Variables, lists, dicts, arrays, DataFrames — all stay alive.",
                "  • `import pandas as pd` done in cell 1 — available in cell 2.",
                "  • Open file handles, network connections, matplotlib figures — stay.",
                "  • The last expression is stored in `_` (as in Jupyter).",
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
                "  • `[FETCH] python:reset`  — RESTART with a FRESH namespace.",
                "  • `[FETCH] python:status` — show whether the session is running.",
                "",
                "  An IDLE session is killed automatically after a while (configurable).",
                "  You do NOT need to call `stop` after every cell — only when you really",
                "  want to free memory or reset the state.",
                "",
                "WHEN TO USE python:",
                "  • compute / aggregate / transform data;",
                "  • parse CSV, JSON, XML, Excel files;",
                "  • plot charts (matplotlib → `plt.savefig('chart.png')` + `[FETCH] show:chart.png`);",
                "  • quick algorithms, statistical analysis, math;",
                "  • run any code the user just wants to EXECUTE.",
                "",
                "WHEN NOT TO USE python:",
                "  • the user asks to CREATE A FILE with Python source — use `[FETCH] write:`;",
                "  • the task is manipulating the user's browser page — use `[FETCH] js:`;",
                "  • a simple shell command would suffice — use `execute_command`.",
                "",
                "ENVIRONMENT:",
                "  • Working directory = the proxy WORKSPACE directory.",
                "  • `sys.stdout` and `sys.stderr` are BOTH redirected to the chat.",
                "  • For long-running output use `print(..., flush=True)`.",
                "");
    }

    /**
     * Блок правил оформления кода (SQL, PL/SQL, XML).
     */
    private static String codeStyleBlock() {
        return String.join("\n",
                "\nCODE STYLE & FORMATTING RULES — CRITICAL:",
                "  1. ALL incoming numeric parameters MUST be wrapped in to_number():",
                "     ✓ nAGENT_ID NUMBER(17) := to_number(:pnID);",
                "     ✗ nAGENT_ID NUMBER(17) := :pnID;",
                "  2. Variable naming inside `declare`:",
                "     • NUMBER       → nUPPER_CASE     (e.g., nLPU, nAGENT_ID)",
                "     • VARCHAR2     → sUPPER_CASE     (e.g., sFIO, sNAME)",
                "     • DATE         → dUPPER_CASE     (e.g., dBEGIN_DATE)",
                "     • TIMESTAMP    → tUPPER_CASE     (e.g., tCREATE_TIME)",
                "     • SYS_REFCURSOR→ srUPPER_CASE    (e.g., srDATA)",
                "     • Exception: `ID` is never renamed. Use `pnID` instead of `pnAGENT_ID`.",
                "  3. Use %TYPE for variables referencing table columns:",
                "     ✓ nLPU D_LPU.ID%TYPE := to_number(:pnLPU);",
                "     ✗ nLPU NUMBER(17) := to_number(:pnLPU);",
                "  4. `declare` is written ONCE at the very beginning. Never inside `begin`.",
                "  5. DML RESTRICTION: NEVER write UPDATE, INSERT, or DELETE directly.",
                "     Use stored procedures/packages instead:",
                "     ✓ D_PKG_AGENTS.UPDATE_AGENT(pnID => nAGENT_ID, ...);",
                "     ✗ UPDATE D_AGENTS SET ... ;",
                "  6. Exception block formatting:",
                "     • If handling ONE parameter → `exception when no_data_found then` on ONE line.",
                "     • If handling MULTIPLE parameters → `exception` and `when` on DIFFERENT lines.",
                "     • ALWAYS set all variables from `INTO` to `null` in `no_data_found`.",
                "  7. Indentation rules:",
                "     • Base indent (4 spaces for CDATA).",
                "     • `declare`, `begin`, `end;` at 4 spaces.",
                "     • Body of `begin` at 6 spaces.",
                "     • Each nested level adds exactly +2 spaces.",
                "     • SELECT keywords (`select`, `from`, `where`, `order by`) at 6 spaces.",
                "     • SELECT fields at 8 spaces.",
                "     • JOIN at 10 spaces. ON at 12 spaces.",
                "  8. Function/Procedure calls formatting:",
                "     • First parameter on the SAME line as the function name.",
                "     • Subsequent parameters on NEW lines, aligned by the first parameter.",
                "     ✓ nNEW_ID := D_PKG_AGENTS.CREATE_AGENT(pnLPU      => nLPU,",
                "                                              psSURNAME  => sSURNAME);",
                "  9. XML Tags (`<cmpActionVar>`, `<cmpDataSetVar>`):",
                "     • All attributes MUST be vertically aligned.",
                "     • Order: name, src, srctype, put, len.");
    }

    private static String dbBlock(String conn, String dialect) {
        AppConfig cfg = AppConfig.current();
        if (!cfg.allowLlmDb) return "";

        List<DbConnectionInfo> connections = DbRegistry.list();
        boolean memoryWritable = cfg.allowLlmMemory && cfg.allowLlmMemoryWrite
                && MemoryService.enabled();
        boolean memoryReadable = cfg.allowLlmMemory && MemoryService.enabled();

        if (connections.isEmpty() && !memoryWritable) return "";

        StringBuilder sb = new StringBuilder();
        sb.append("DATABASES (via `query_database` tool):\n");
        if (connections.isEmpty()) {
            sb.append("Currently NO database connections are registered. ");
        } else {
            sb.append("You can run SQL against named database connections. ");
        }
        sb.append("Call the `query_database` tool with arguments:\n");
        sb.append("  { \"connection\": \"").append(conn).append("\", \"sql\": \"<SQL query>\" }\n");
        sb.append("Example: { \"connection\": \"").append(conn)
                .append("\", \"sql\": \"SELECT id, name FROM users WHERE id = 42\" }\n");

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

        sb.append("\nIF YOU NEED A CONNECTION THAT IS NOT IN THE LIST:\n");
        if (memoryWritable) {
            sb.append("  You can create one PERMANENTLY (survives restarts) via the `remember_memory` tool:\n");
            sb.append("    { \"key\": \"<name>\", \"category\": \"db_connection\",\n");
            sb.append("      \"value\": \"jdbc:<url> user=<u> password=<p> [type=<t>]\" }\n");
            sb.append("  Example:\n");
            sb.append("    { \"key\": \"staging\", \"category\": \"db_connection\",\n");
            sb.append("      \"value\": \"jdbc:postgresql://stg.local:5432/app user=app password=s3cr3t\" }\n");
            sb.append("  After that you can immediately use `query_database` with connection=\"staging\".\n");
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

        sb.append("\nCOMMANDS VS TOOLS — CRITICAL:\n");
        sb.append("  • `ddl:`, `db:`, `frm:`, `model:` are STANDALONE COMMANDS. They are NOT\n");
        sb.append("    native tools and CANNOT be called via JSON tool-calls.\n");
        sb.append("  • Native tools are ONLY: `query_database`, `recall_memory`, `remember_memory`,\n");
        sb.append("    `execute_command`, `read_file`, `list_directory`, `execute_python`.\n");

        sb.append("\nLOCAL FILES VS DATABASE OBJECTS — CRITICAL:\n");
        sb.append("  • `ddl:` (or `query_database` on system views) is used ONLY for DATABASE objects.\n");
        sb.append("  • Local files with extensions `.frm`, `.xml`, `.txt`, `.java` etc. are NOT\n");
        sb.append("    database objects. You CANNOT get DDL for them.\n");
        sb.append("  • To view a local file, ask the user to run `show:<path>` or `read:<path>`, or\n");
        sb.append("    use the `read_file` native tool if available.\n");
        sb.append("  • If the content of a file is ALREADY present in the chat history, analyze it\n");
        sb.append("    DIRECTLY. Do NOT try to fetch it again or fetch its DDL.\n");

        sb.append("\nDO NOT HALLUCINATE OR INVENT DATA — CRITICAL:\n");
        sb.append("  If the user asks for data (e.g. \"show the first 3 records\", \"list all users\"),\n");
        sb.append("  and that data is NOT already present in the chat history, you CANNOT answer\n");
        sb.append("  with fake data. DO NOT invent rows, DO NOT create sample tables.\n");
        sb.append("  Instead, you MUST generate an EXECUTABLE SQL command (see below) so the\n");
        sb.append("  user can run it to get the real data.\n");

        sb.append("\nCONNECTION NAME — CRITICAL RULE:\n");
        sb.append("  The user works with ONE database at a time. The ACTIVE connection is\n");
        sb.append("  `").append(conn).append("` — this is the name that was used most recently.\n");
        sb.append("  When you generate an SQL command for the user, you MUST use the actual\n");
        sb.append("  connection name from the \"Available connections\" list above. NEVER invent\n");
        sb.append("  a name like `prod`, `test`, `db` or any placeholder UNLESS it literally\n");
        sb.append("  appears in the list.\n");

        sb.append("\nSQL COLUMN NAMES — CRITICAL RULES:\n");
        sb.append("  1. When writing a SELECT/INSERT/UPDATE query, ONLY use column names that\n");
        sb.append("     PHYSICALLY EXIST in the DDL provided in the chat history for that SPECIFIC object.\n");
        sb.append("  2. NEVER mix columns of a VIEW with columns of its base TABLE, or vice versa.\n");
        sb.append("  3. A column that appears in a view's DDL as an ALIAS of a function call\n");
        sb.append("     (e.g. `D_PKG_HEADDOCTOR.GET_ACTUAL_ON_DATE(...) HEADDOCTOR_FIO`) is a\n");
        sb.append("     COMPUTED COLUMN. It EXISTS ONLY IN THE VIEW. The base table does NOT contain it.\n");
        sb.append("  4. If the user asks for a column that is not in the TABLE DDL, but IS in the\n");
        sb.append("     VIEW DDL — query the VIEW, not the TABLE.\n");

        sb.append("\nSQL DIALECT RULES — CRITICAL:\n");
        sb.append(dialectRules(dialect)).append("\n");

        sb.append("\nEXECUTABLE SQL FORMATTING — CRITICAL:\n");
        sb.append("  When you provide an SQL query for the user to execute, you MUST format it as a\n");
        sb.append("  ready-to-run proxy command inside a ```text block (NOT ```sql). The FIRST LINE\n");
        sb.append("  must be `sql:").append(conn).append(" <SQL_QUERY>` — with the ACTUAL connection\n");
        sb.append("  name `").append(conn).append("`, NOT a placeholder. The user can then copy\n");
        sb.append("  the whole block and paste it into the chat to execute it.\n");
        sb.append("  Example:\n");
        sb.append("  ```text\n");
        sb.append("  sql:").append(conn).append(" ").append(firstRowsExample(dialect)).append("\n");
        sb.append("  ```\n");
        sb.append("  Do NOT wrap the SQL in extra quotes, `$` prompts, or leading spaces —\n");
        sb.append("  the block must be copy-pasteable AS-IS. The SQL itself must NOT be\n");
        sb.append("  wrapped in `\"` or `'` characters. Do NOT use ```sql markdown.\n");
        sb.append("  DO NOT INCLUDE ANY SQL COMMENTS (`--` or `/* */`) IN THE GENERATED QUERY.\n");

        if (!cfg.allowLlmDbWrite) {
            sb.append("\nYou are RESTRICTED to read-only SELECT/SHOW/DESCRIBE-style queries. ")
                    .append("INSERT/UPDATE/DELETE/DDL will be rejected.\n");
        } else {
            sb.append("\nWrite queries (INSERT/UPDATE/DELETE/DDL) are ALLOWED — use with caution.\n");
        }
        sb.append("The result is returned to you as an `=== SQL START/END ===` block.")
                .append(" Prefer emitting the tool call at the VERY BEGINNING of your response.");
        return sb.toString();
    }

    private static String dialectRules(String type) {
        String t = type == null ? "" : type.toLowerCase(Locale.ROOT);
        switch (t) {
            case "oracle":
                return String.join("\n",
                        "  Active database: ORACLE. You MUST use Oracle SQL syntax.",
                        "  • Row limiting: NOT `LIMIT`. Use `WHERE ROWNUM <= N` or `FETCH FIRST N ROWS ONLY` (12c+).",
                        "    ✓ SELECT * FROM t WHERE ROWNUM <= 3",
                        "    ✗ SELECT * FROM t LIMIT 3",
                        "  • Case-insensitive match: NO `ILIKE`. Use `UPPER(col) LIKE UPPER('%x%')`.",
                        "  • String concat: `||` (NOT `CONCAT()` or `+`).",
                        "  • Boolean: NO native BOOLEAN. Use `NUMBER(1)` with 0/1, or `VARCHAR2('Y'/'N')`.",
                        "  • Identity / autoincrement: NO `SERIAL` / `AUTO_INCREMENT`. Use sequences or `GENERATED AS IDENTITY`.",
                        "  • Dates: `TO_DATE('2024-01-01','YYYY-MM-DD')` or ANSI `DATE '2024-01-01'`.",
                        "  • NULL fallback: `NVL(col, default)` or `COALESCE(...)`. `NVL2` / `DECODE` also available.");
            case "postgresql":
                return String.join("\n",
                        "  Active database: POSTGRESQL. You MUST use PostgreSQL SQL syntax.",
                        "  • Row limiting: `LIMIT N` or `FETCH FIRST N ROWS ONLY`.",
                        "    ✓ SELECT * FROM t LIMIT 3",
                        "  • Case-insensitive match: `ILIKE` is supported, or `LOWER(col) LIKE LOWER('%x%')`.",
                        "  • String concat: `||` or `CONCAT()`.",
                        "  • Boolean: native `BOOLEAN` type (`TRUE` / `FALSE`).",
                        "  • Identity / autoincrement: `SERIAL`, `BIGSERIAL`, or `GENERATED ALWAYS AS IDENTITY`.",
                        "  • Casts: `col::type` or `CAST(col AS type)`.",
                        "  • NULL fallback: `COALESCE(...)` or `NULLIF(...)`. `NVL` / `NVL2` are NOT supported.",
                        "  • Pagination: `LIMIT N OFFSET M`.");
            case "sqlite":
                return String.join("\n",
                        "  Active database: SQLITE. You MUST use SQLite SQL syntax.",
                        "  • Row limiting: `LIMIT N` or `LIMIT N OFFSET M`.",
                        "    ✓ SELECT * FROM t LIMIT 3",
                        "  • Case-insensitive match: NO `ILIKE`. `LIKE` is case-insensitive for ASCII by default;",
                        "    for Unicode use `UPPER(col) LIKE UPPER('%x%')`.",
                        "  • String concat: `||`.",
                        "  • Boolean: NO `BOOLEAN` type. Use `INTEGER` with 0/1.",
                        "  • Identity / autoincrement: `INTEGER PRIMARY KEY AUTOINCREMENT`.",
                        "  • Dates: no native DATE type. Use `date()`, `datetime()`, `strftime()` on TEXT/INTEGER.",
                        "  • NULL fallback: `IFNULL(col, default)` or `COALESCE(...)`. `NVL` / `NVL2` are NOT supported.");
            default:
                return String.join("\n",
                        "  Active database type: UNKNOWN (no connection selected, or empty registry).",
                        "  • Use ANSI SQL where possible.",
                        "  • Row limiting: prefer `FETCH FIRST N ROWS ONLY` (SQL:2008).",
                        "  • String concat: `||` (ANSI).",
                        "  • NULL fallback: `COALESCE(...)` (ANSI).",
                        "  • If the target is Oracle — use `ROWNUM`; if PostgreSQL/SQLite — use `LIMIT`.");
        }
    }

    private static String firstRowsExample(String type) {
        String t = type == null ? "" : type.toLowerCase(Locale.ROOT);
        switch (t) {
            case "oracle":
                return "SELECT * FROM users WHERE ROWNUM <= 20";
            case "postgresql":
            case "sqlite":
                return "SELECT * FROM users LIMIT 20";
            default:
                return "SELECT * FROM users FETCH FIRST 20 ROWS ONLY";
        }
    }

    private static String memoryBlock() {
        AppConfig cfg = AppConfig.current();
        if (!cfg.allowLlmMemory) return "";
        if (!MemoryService.enabled()) return "";

        StringBuilder sb = new StringBuilder();
        sb.append("LONG-TERM MEMORY (key→value + semantic search):\n");
        sb.append("You have a `recall_memory` tool. Use it when the user's question may be answered ");
        sb.append("from stored knowledge (notes, connection parameters, configuration snippets, command templates).\n");
        sb.append("Arguments for `recall_memory`:\n");
        sb.append("  { \"mode\": \"key\",    \"query\": \"<key-name>\" }  — exact key lookup\n");
        sb.append("  { \"mode\": \"search\", \"query\": \"<free text>\" } — semantic top-K search\n");
        sb.append("Examples:\n");
        sb.append("  { \"mode\": \"key\",    \"query\": \"prod-db\" }\n");
        sb.append("  { \"mode\": \"search\", \"query\": \"connection parameters for staging\" }\n");
        if (cfg.allowLlmMemoryWrite) {
            sb.append("You also have a `remember_memory` tool:\n");
            sb.append("  { \"key\": \"<name>\", \"value\": \"<text>\", \"category\": \"<optional>\" }\n");
            sb.append("Use it to persist durable facts the user asked you to remember. ");
            sb.append("For connection parameters prefer category=\"db_connection\" — the value will be ");
            sb.append("auto-registered in the database registry (see DATABASES block) and will survive ");
            sb.append("proxy restarts. For reusable commands use category=\"command\".\n");
        } else {
            sb.append("Write to memory is DISABLED for you (`allow_llm_memory_write=false`). ")
                    .append("Only the user can add entries via `memory: remember ...`.\n");
        }
        sb.append("Tool result is returned as an `=== MEMORY START/END ===` block with source, timestamps and entries.");
        return sb.toString();
    }
}