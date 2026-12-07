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
        protocol.append(headerBlock(conn));
        protocol.append("\n").append(visibleBaseBlock());
        if (cfg.allowLlmExec) {
            protocol.append("\n").append(execBlock());
            protocol.append("\n").append(osBlock());
        }
        protocol.append("\n").append(whenToUseBlock());
        protocol.append("\n").append(pathsBlock());

        // === БРАУЗЕРНЫЕ ВОЗМОЖНОСТИ — ВЫШЕ РАБОТЫ С ФАЙЛАМИ ===
        // js:, python: и html-предпросмотр должны быть видны модели РАНЬШЕ,
        // чем громоздкий workspaceBlock(), иначе она выбирает write: вместо
        // js:/python: для соответствующих задач.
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
            protocol.append("\n").append(workspaceBlock());
        }

        protocol.append("\n").append(codeStyleBlock());
        protocol.append("\n").append(examplesBlock(conn));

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

    private static String headerBlock(String conn) {
        return String.join("\n",
                "[FETCH-PROTOCOL]",
                "",
                "You can request additional context before answering. Use this when the",
                "user's question depends on content you do not currently have.",
                "",
                "Emit one or more directives on their own lines, each starting with [FETCH]",
                "followed immediately by the fetch command. There are three CATEGORIES:",
                "",
                "A) CONTEXT-ONLY (content is loaded into your context; the human user",
                "   does NOT see the content directly — only a short progress line):",
                "",
                "     [FETCH] read:<path>            — load a single text file",
                "     [FETCH] readdir:<path>         — load all text files in a directory (RECURSIVELY)",
                "     [FETCH] curl:<curl-args>       — fetch via system curl (GET/POST/headers/etc.)",
                "     [FETCH] sql:<name> <SELECT ...>— run a SQL query against a named DB connection",
                "     [FETCH] recall:key:<name>      — read an entry from long-term memory",
                "     [FETCH] recall:search:<query>  — semantic search in long-term memory",
                "",
                "   ACTUAL connection name to use in examples: `" + conn + "`");
    }

    private static String visibleBaseBlock() {
        return String.join("\n",
                "",
                "B) VISIBLE + HISTORY (content is streamed to the user in the chat AND",
                "   recorded in conversation history, so subsequent answers account for it):",
                "",
                "     [FETCH] show:<path>            — read a file (or list a dir) and DISPLAY it",
                "     [FETCH] grep:<text> [in <path>] [-i]",
                "                                    — search for a text fragment in files under",
                "                                      a directory (recursive)",
                "     [FETCH] write:<path> \\n <content>",
                "                                    — CREATE or overwrite a file with the given content.",
                "                                      Content starts on the NEXT line (multiline supported).",
                "                                      If the path has subdirectories, they are created automatically.",
                "     [FETCH] delete:<path>          — delete a file or empty directory.");
    }

    private static String execBlock() {
        return String.join("\n",
                "",
                "     [FETCH] exec:<shell-command>   — run a non-interactive shell command",
                "",
                "   IMPORTANT about exec: it runs on the machine hosting this proxy with the",
                "   privileges of the proxy process. Use it for read-only, informational",
                "   commands only. exec: is NON-INTERACTIVE — stdin is closed.");
    }

    private static String whenToUseBlock() {
        return String.join("\n",
                "",
                "   WHEN TO USE WHICH:",
                "     • read: / readdir: / curl: — when YOU need the content but the user",
                "       does not need to see it.",
                "     • show: — when you want to PRESENT a file's contents to the user.",
                "     • write: — when you need to CREATE a NEW FILE or REWRITE an existing",
                "       file with a given path. This does NOT affect the user's currently",
                "       open page in the browser.",
                "     • js: — when the user asks you to MODIFY, INSPECT or INTERACT with",
                "       the CURRENTLY OPEN page: highlight, extract, click, scroll, count",
                "       elements, change styles of live elements. NEVER use write: for these.",
                "     • python: — when the user asks you to COMPUTE, ANALYZE, TRANSFORM data,",
                "       run a quick script, plot a chart, parse CSV/JSON, or execute any Python",
                "       snippet. NEVER use write: for a script the user just wants to RUN —",
                "       use python: instead (it executes immediately and shows the result).",
                "     • delete: — when you need to REMOVE a file.",
                "     • grep: — when you need to FIND where some symbol lives.",
                "     • sql:  — when you need data from a relational database (see DATABASES below).",
                "     • recall:key:<name> / recall:search:<query> — when the user asks about",
                "       something that may be stored in the long-term memory (see MEMORY below).",
                "     • exec: (if available) — when you need to inspect runtime state.",
                "     • If you just need to list files, use `exec:dir <path>` (Windows) or `exec:ls -la <path>` (Unix).");
    }

    private static String pathsBlock() {
        return String.join("\n",
                "",
                "Path rules for read:/readdir:/show:/write:/delete:/grep:",
                "  • `path` or `./path` — relative to the WORKSPACE directory (see WORKSPACE below).",
                "  • `~/path` — relative to the user home.",
                "  • `/abs/path` or `C:\\\\abs\\\\path` — absolute.",
                "  • `@path` — relative to the directory of the LAST read file.",
                "  • `@<name>/path` — relative to a NAMED DIRECTORY (e.g. `@web/index.html`).");
    }

    private static String examplesBlock(String conn) {
        return String.join("\n",
                "",
                "Examples:",
                "  [FETCH] read:@../config/settings.xml",
                "  [FETCH] grep:executeCapture in C:\\\\proj\\\\src",
                "  [FETCH] show:@../config/settings.xml",
                "  [FETCH] write:src/Main.java",
                "  public class Main { ... }",
                "  [FETCH] write:@web/index.html",
                "  <html><body>...</body></html>",
                "  [FETCH] sql:" + conn + " SELECT id, name FROM users WHERE id = 42",
                "  [FETCH] recall:key:prod-db",
                "  [FETCH] js:alert('Hello from LLM')",
                "  [FETCH] python:",
                "  import math",
                "  print(math.pi)",
                "",
                "If you do not need additional context, answer normally and do NOT emit any",
                "[FETCH] directives.",
                "[/FETCH-PROTOCOL]");
    }

    private static String workspaceBlock() {
        AppConfig cfg = AppConfig.current();
        return String.join("\n",
                "",
                "WORKSPACE & FILE CREATION — IMPORTANT:",
                "  • You have the ability to CREATE and DELETE files using `[FETCH] write:` and `[FETCH] delete:`.",
                "  • If you create a file with a RELATIVE path (e.g., `write:src/Main.java`), it will be",
                "    created inside the WORKSPACE directory: `" + cfg.workspaceDir + "`.",
                "  • When the user asks you to write a file, ALWAYS use `[FETCH] write:<path>` and output",
                "    the file content on the NEXT lines (multiline is supported).",
                "  • If the user asks to place the file in a specific directory (e.g., 'web content'),",
                "    use a NAMED DIRECTORY if one is available (e.g., `@web/`).",
                "",
                "CRITICAL RULE FOR FILE CREATION:",
                "  • When you create a file using `[FETCH] write:`, you MUST output the ENTIRE file content in one go.",
                "  • DO NOT abbreviate, DO NOT use placeholders like `...`, `// rest of code here`, `/* ... */`, `<truncated>`, or any other shorthand.",
                "  • The file will be saved EXACTLY as you write it. If the file is long, output it fully — even if it takes many tokens.",
                "  • Failure to provide the full content will result in a broken file on the user's disk.",
                "",
                "Example:",
                "  [FETCH] write:src/Main.java",
                "  public class Main {",
                "      public static void main(String[] args) {",
                "          System.out.println(\"Hello\");",
                "      }",
                "  }");
    }

    /**
     * Интерактивный HTML-ответ: fenced-блок ```html``` рендерится в чате
     * как песочница-iframe с исполняемым JavaScript.
     */
    private static String htmlPreviewBlock() {
        return String.join("\n",
                "",
                "INTERACTIVE HTML IN THE RESPONSE — IMPORTANT:",
                "  In addition to [FETCH] directives, you can output part of your answer as a",
                "  live HTML page. The chat client renders such a page inside a sandboxed",
                "  <iframe> directly in the conversation, and JavaScript inside it WILL execute.",
                "",
                "HOW (this is NOT a [FETCH] directive — it is a normal fenced code block):",
                "  Put the page between an opening fence ```html and a closing fence ``` on",
                "  their own lines. Everything in between becomes the iframe's srcDoc.",
                "  Example layout:",
                "",
                "    ```html",
                "    <!DOCTYPE html>",
                "    <html>... your page ...</html>",
                "    ```",
                "",
                "WHEN TO USE a ```html block:",
                "  • calculators, converters, generators;",
                "  • charts / diagrams (canvas, SVG, Chart.js via CDN);",
                "  • animations and small games;",
                "  • forms with client-side validation and handling;",
                "  • widgets: timer, counter, todo list, color picker, etc.;",
                "  • any data visualization that does not fit a markdown table.",
                "",
                "WHEN NOT TO USE:",
                "  • plain text, lists, tables, non-HTML code — format those as usual;",
                "  • if the user asks to SHOW the HTML source, give it inline or in a",
                "    ```text block — a ```html block would be EXECUTED, not displayed;",
                "  • if no interactivity is needed — do not create an iframe just for looks.",
                "",
                "SANDBOX CONSTRAINTS — the iframe is isolated from the host application:",
                "  • ALLOWED: alert / confirm / prompt, canvas, Web Storage *inside the iframe*,",
                "    fetch/XHR to public CORS-enabled APIs, forms, downloads, popups.",
                "  • FORBIDDEN: access to the parent document, its localStorage or cookies,",
                "    same-origin requests to the app's own backend. The iframe origin is `null`.",
                "    Do NOT try to read or write the host application's state — it will fail.",
                "",
                "AUTHORING GUIDELINES:",
                "  • Prefer self-contained pages: inline <style> and <script>. If you need a",
                "    third-party library (Chart.js, D3, etc.), load it from a pinned-version",
                "    CDN URL (e.g. https://cdn.jsdelivr.net/npm/chart.js@4.4.0/...).",
                "  • Start with `<!DOCTYPE html>`, then `<html>`, `<head>` with",
                "    `<meta charset=\"utf-8\">` and",
                "    `<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">`,",
                "    then `<body>`. A bare fragment is also accepted, but a full document",
                "    gives predictable rendering.",
                "  • Use a readable base style, e.g. `font-family: system-ui, sans-serif;`,",
                "    sensible padding, and a light background — the iframe does NOT inherit",
                "    the chat's theme.",
                "  • Make the page responsive: `width: 100%`, `box-sizing: border-box`,",
                "    avoid fixed pixel widths that overflow on mobile.",
                "  • A short natural-language sentence before and/or after the block helps",
                "    the user understand what they are looking at.",
                "",
                "EXAMPLE — a working counter:",
                "",
                "  Here is a small counter you can click:",
                "",
                "  ```html",
                "  <!DOCTYPE html>",
                "  <html lang=\"en\"><head><meta charset=\"utf-8\">",
                "  <meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">",
                "  <style>",
                "    body { font-family: system-ui, sans-serif; padding: 16px; margin: 0; }",
                "    button { padding: 8px 16px; font-size: 16px; cursor: pointer; }",
                "    #out { margin-top: 12px; font-size: 24px; font-weight: 600; }",
                "  </style></head>",
                "  <body>",
                "    <button id=\"inc\">+1</button>",
                "    <div id=\"out\">0</div>",
                "    <script>",
                "      let n = 0;",
                "      const out = document.getElementById('out');",
                "      document.getElementById('inc').onclick = () => { out.textContent = ++n; };",
                "    </script>",
                "  </body></html>",
                "  ```",
                "",
                "NOTE on streaming: while your answer is still streaming, the client shows",
                "the HTML block as source code; the live preview and script execution start",
                "automatically once generation is complete. Do not emit [FETCH] directives",
                "in an attempt to \"run\" the page — just output the ```html block.");
    }

    /**
     * Блок правил для выполнения JavaScript в браузере пользователя.
     * ВАЖНО: этот блок должен идти в промпте ВЫШЕ workspaceBlock(),
     * иначе LLM склонна выбирать write: вместо js: для задач
     * «изменить что-то на странице».
     */
    private static String jsBlock() {
        return String.join("\n",
                "",
                "JAVASCRIPT IN THE USER'S BROWSER — CRITICAL:",
                "  You can execute JavaScript in the user's CURRENT browser tab.",
                "  This is done with the `[FETCH] js:` directive.",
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
                "  You can save reusable scripts to long-term memory and run them later.",
                "  • SAVE (code goes on the NEXT lines):",
                "    [FETCH] js:save <script_name> <description>",
                "    <your_js_code_here>",
                "  • EXECUTE a saved script:",
                "    [FETCH] js:<script_name>",
                "  • LIST saved scripts:",
                "    [FETCH] js:list",
                "  • DELETE a script:",
                "    [FETCH] js:delete <script_name>",
                "",
                "  If the user asks for a task that you might already have a script for,",
                "  first run `[FETCH] js:list`, then `[FETCH] js:<name>` if it matches.",
                "",
                "  After implementing a NEW script successfully, consider saving it with",
                "  `[FETCH] js:save <name> <description>` so you can reuse it later.",
                "");
    }

    /**
     * Блок правил для выполнения Python-кода в Jupyter-подобной сессии.
     * ВАЖНО: должен идти в промпте ВЫШЕ workspaceBlock() (рядом с jsBlock),
     * иначе LLM будет выбирать write:script.py вместо python: для задач
     * «посчитай / разбери / построй график».
     */
    private static String pythonBlock() {
        return String.join("\n",
                "",
                "PYTHON EXECUTION (Jupyter-like session) — CRITICAL:",
                "  You can run Python code in a PERSISTENT session — like cells in Jupyter",
                "  Notebook. The session KEEPS STATE between calls: variables, imported",
                "  modules, defined functions and classes remain available for the next cell.",
                "",
                "HOW TO EXECUTE (two forms):",
                "  • `[FETCH] python:<code>`  — execute and return the result to YOU (LLM).",
                "  • `[FETCH] python+:<code>` — same, but also allows follow-up analysis",
                "                               in the SAME assistant turn.",
                "",
                "  For MULTI-LINE code put the ENTIRE block on the lines AFTER the directive:",
                "",
                "    [FETCH] python:",
                "    import math",
                "    x = 10",
                "    print(math.sqrt(x))",
                "",
                "  Or use a single line for one-liners:",
                "",
                "    [FETCH] python:print(sum(range(1, 101)))",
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
                "  • `print(...)` output is NOT sent back to you — only user sees it.",
                "    To inspect a value, use the LAST EXPRESSION of the cell: its repr()",
                "    is returned as the result. Example:",
                "      [FETCH] python:",
                "      df.shape",
                "    → you will receive `(1000, 15)` as result.",
                "",
                "MANAGING THE SESSION — IMPORTANT:",
                "  • `[FETCH] python:stop`   — STOP the session and free memory. Use when",
                "                              you are done (large DataFrames / models),",
                "                              or the state got polluted.",
                "  • `[FETCH] python:reset`  — RESTART with a FRESH namespace. Equivalent",
                "                              to stop + a new cell: old variables are gone.",
                "  • `[FETCH] python:status` — show whether the session is running, PID,",
                "                              cell count and idle time.",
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
                "  • the user asks to CREATE A FILE with Python source — use `write:`;",
                "  • the task is manipulating the user's browser page — use `js:`;",
                "  • a simple shell command would suffice — use `exec:`.",
                "",
                "ENVIRONMENT:",
                "  • Working directory = the proxy WORKSPACE directory.",
                "  • `sys.stdout` and `sys.stderr` are BOTH redirected to the chat,",
                "    so `print(...)` and `sys.stderr.write(...)` look the same.",
                "  • For long-running output use `print(..., flush=True)`.",
                "  • If the interpreter is missing, the proxy returns a clear error.",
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
        sb.append("\nDATABASES (query access via [FETCH] sql:<name> <query>):\n");

        if (connections.isEmpty()) {
            sb.append("Currently NO database connections are registered. ");
        } else {
            sb.append("You may run SQL against named database connections. ");
        }
        sb.append("Example: [FETCH] sql:").append(conn).append(" SELECT id, name FROM users WHERE id = 42\n");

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

        sb.append("\nCOMMANDS VS EXPANDERS — CRITICAL:\n");
        sb.append("  • `ddl:`, `db:`, `frm:`, `model:` are STANDALONE COMMANDS. They CANNOT be\n");
        sb.append("    used inside `[FETCH]`. If you need to run them, just output the command\n");
        sb.append("    on its own line (without `[FETCH]`), or ask the user to run it.\n");
        sb.append("  • `[FETCH]` is ONLY for expanders: read:, readdir:, show:, write:, delete:, grep:, curl:, sql:,\n");
        sb.append("    exec:, recall:, remember:, js:, python:, python+:.\n");

        sb.append("\nLOCAL FILES VS DATABASE OBJECTS — CRITICAL:\n");
        sb.append("  • `ddl:` is used ONLY for DATABASE objects (Tables, Views, Packages, Functions).\n");
        sb.append("  • Local files with extensions `.frm`, `.xml`, `.txt`, `.java` etc. are NOT\n");
        sb.append("    database objects. You CANNOT get DDL for them.\n");
        sb.append("  • To view a local file, use `[FETCH] show:<path>` or `[FETCH] read:<path>`.\n");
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
        sb.append("Query result is injected as an `=== SQL START/END ===` block with columns and rows.");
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
                return "SELECT id, name FROM users WHERE ROWNUM <= 20";
            case "postgresql":
            case "sqlite":
                return "SELECT id, name FROM users LIMIT 20";
            default:
                return "SELECT id, name FROM users FETCH FIRST 20 ROWS ONLY";
        }
    }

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
            sb.append("Typical categories: \"text\" (default), \"command\", \"db_connection\", \"named_directory\", \"js_script\".\n");
            sb.append("Category `db_connection` additionally auto-registers the value in the ");
            sb.append("database registry (see DATABASES block above). Value format for that case: ");
            sb.append("`jdbc:<url> user=<u> password=<p> [type=<oracle|postgresql|sqlite>]`.\n");
            sb.append("Category `named_directory` auto-registers the value as a named directory for file creation. ");
            sb.append("Value format: `C:\\path\\to\\dir`.\n");
            sb.append("Writes are permitted by config (`allow_llm_memory_write=true`).\n");
        } else {
            sb.append("Write to memory is DISABLED for you (`allow_llm_memory_write=false`); ")
                    .append("only the user can add entries via `memory: remember ...`.\n");
        }
        sb.append("Recall result is injected as an `=== MEMORY START/END ===` block with source, timestamps and entries. ");
        sb.append("Remember result is injected as `=== MEMORY-WRITE START/END ===`.");
        return sb.toString();
    }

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