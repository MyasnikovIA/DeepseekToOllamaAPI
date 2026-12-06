package ru.miacomsoft.api.hermes;

import ru.miacomsoft.api.db.DbConnectionInfo;
import ru.miacomsoft.api.db.DbRegistry;
import ru.miacomsoft.api.memory.MemoryService;
import ru.miacomsoft.api.utils.AppConfig;

import java.util.List;

/**
 * Hermes-промпт: [SYSTEM INSTRUCTION: TOOL MODE] — инструкция использовать
 * нативные JSON tool-calls вместо текстовых [FETCH]-директив.
 */
public final class HermesPrompt {

    public static final String TOOL_MODE_MARKER = "[SYSTEM INSTRUCTION: TOOL MODE]";

    private HermesPrompt() {}

    public static String toolModeHint() {
        String os = System.getProperty("os.name", "").toLowerCase();
        boolean isWin = os.contains("win");
        String osName = System.getProperty("os.name", "?");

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
                ex2));

        String db = dbBlock();
        if (!db.isEmpty()) sb.append("\n").append(db);

        String mem = memoryBlock();
        if (!mem.isEmpty()) sb.append("\n").append(mem);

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

    /**
     * Блок DATABASES для tool-mode: инструмент "query_database" должен быть
     * объявлен в tools[] (OpenAIChatHandler / AnthropicMessagesHandler добавляют
     * его автоматически при allow_llm_db=true).
     *
     * Содержит КРИТИЧЕСКОЕ правило про имена колонок (SQL COLUMN NAMES).
     */
    private static String dbBlock() {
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
        sb.append("  { \"connection\": \"<name>\", \"sql\": \"<SQL query>\" }\n");
        sb.append("Example: { \"connection\": \"prod\", \"sql\": \"SELECT id, name FROM users WHERE id = 42\" }\n");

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

        // ============================================================
        //  КРИТИЧЕСКОЕ ПРАВИЛО ПРО КОЛОНКИ SQL
        // ============================================================
        sb.append("\nSQL COLUMN NAMES — CRITICAL RULES:\n");
        sb.append("  1. When writing a SELECT/INSERT/UPDATE query, ONLY use column names that\n");
        sb.append("     PHYSICALLY EXIST in the DDL (CREATE TABLE / Oracle View) provided in the\n");
        sb.append("     chat history for that SPECIFIC object.\n");
        sb.append("  2. NEVER mix columns of a VIEW with columns of its base TABLE, or vice versa.\n");
        sb.append("     A view and its base table often have DIFFERENT column sets!\n");
        sb.append("  3. A column that appears in a view's DDL as an ALIAS of a function call\n");
        sb.append("     (e.g. `D_PKG_HEADDOCTOR.GET_ACTUAL_ON_DATE(...) HEADDOCTOR_FIO`) is a\n");
        sb.append("     COMPUTED COLUMN. It EXISTS ONLY IN THE VIEW. The base table does NOT\n");
        sb.append("     contain it. Querying the base table with such a column causes ORA-00904.\n");
        sb.append("  4. If the user asks for a column that is not in the TABLE DDL, but IS in the\n");
        sb.append("     VIEW DDL — query the VIEW, not the TABLE.\n");
        sb.append("  5. When in doubt, ask the user to run `ddl: <conn> <obj1> <obj2>` to load the\n");
        sb.append("     actual DDL of the objects you plan to query, then base your SQL strictly\n");
        sb.append("     on those column names.\n");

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

    /**
     * Блок LONG-TERM MEMORY для tool-mode:
     *   - "recall_memory" — читает записи по key или через semantic search;
     *   - "remember_memory" — пишет новую пару key→value (только если allow_llm_memory_write=true).
     */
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